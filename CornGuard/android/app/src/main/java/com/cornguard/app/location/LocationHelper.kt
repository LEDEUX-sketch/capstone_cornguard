package com.cornguard.app.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.LocationAvailability
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Best-effort, permission-agnostic location lookup for optionally geotagging a scan
 * (claude/04_DEVELOPMENT_RULES.md #9 — location is optional metadata, denial must degrade
 * gracefully, never block scanning). GPS needs no internet, so this works offline. No Play
 * Services Location dependency needed.
 *
 * A fix is only used if it is provably recent: its age, measured on the boot clock
 * ([Location.getElapsedRealtimeNanos]), must be between 0 and [MAX_FIX_AGE_MS]. Within
 * [FRESH_FIX_TIMEOUT_MS] in total it tries, in order:
 *  1. the platform's current location per provider (often answered instantly from its cache);
 *  2. if that answer is missing or not provably recent, a live update — the provider is switched on
 *     and the first fix that arrives after the request is taken.
 * Otherwise it returns null rather than a stale fix: a scan tagged with where the farmer was hours
 * ago, or in another field, is worse than none (the scan then falls back to its barangay's interior
 * point, see [BarangayResolver.placeScan]).
 *
 * Step 2 exists because a cached fix with a bogus timestamp can look "fresh" forever. The API 30
 * emulator stamps GPS fixes with wall-clock time instead of boot time, so the platform kept
 * returning the cached fix, never switched GPS on, and dropped every new emulator position — every
 * scan got the previous test point.
 *
 * Callers MUST check [com.cornguard.app.permissions.PermissionManager.isGranted] for
 * [com.cornguard.app.permissions.AppPermission.LOCATION] before calling — this class does not
 * check permissions itself, it just reads whatever the platform will give it.
 */
class LocationHelper(private val appContext: Context) {

    @SuppressLint("MissingPermission")
    suspend fun getLastKnownLocation(): Location? {
        val manager = appContext.getSystemService<LocationManager>() ?: return null
        val enabled = runCatching { manager.getProviders(true) }.getOrNull().orEmpty()
        val providers = PREFERRED_PROVIDERS.filter { it in enabled }
        if (providers.isEmpty()) return null

        val result = withTimeoutOrNull(FRESH_FIX_TIMEOUT_MS) {
            for (provider in providers) {
                currentLocation(manager, provider)?.takeIf { isRecent(it) }?.let { return@withTimeoutOrNull it }
            }
            // Nothing provably recent cached: switch a provider on and wait for a new fix.
            liveUpdate(manager, providers)
        }
        if (result != null) return result

        // Timed out: a last-known fix still counts if it is provably recent.
        return withContext(Dispatchers.IO) {
            providers
                .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                .filter { isRecent(it) }
                .maxByOrNull { it.elapsedRealtimeNanos }
        }
    }

    /** Whether the phone's location setting is on (GPS can't give a fix otherwise). */
    fun isLocationEnabled(): Boolean {
        val manager = appContext.getSystemService<LocationManager>() ?: return false
        return LocationManagerCompat.isLocationEnabled(manager)
    }

    /**
     * Live fixes for walking a farm boundary (FarmBoundaryFragment), about one a second. Works offline.
     *
     * With Google Play services (almost every phone): Google's fused location at high accuracy. It
     * runs satellite GPS and blends in Wi-Fi/cell data, so it locks faster and updates steadily, as in
     * Google Maps. Without it: the platform's satellite GPS, plus a rough network position every few
     * seconds. Raw GPS alone left farmers on "waiting for a signal" with no points on a street where
     * the phone never got a satellite fix (field test 2026-12-05).
     *
     * Callers keep a fix as a boundary point only if [isPreciseSource] and its accuracy is good
     * enough (BoundaryRecording.MAX_ACCURACY_M). Fails (closes with an error) if location is
     * switched off, instead of waiting forever. Stays on until the collector stops.
     */
    fun gpsUpdates(): Flow<Location> = if (hasPlayServices()) fusedUpdates() else platformUpdates()

    /** Fused or satellite fixes may become boundary points; Wi-Fi/cell-only ("network") never. */
    fun isPreciseSource(location: Location): Boolean =
        location.provider == LocationManager.GPS_PROVIDER || location.provider == FUSED

    private fun hasPlayServices(): Boolean = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(appContext) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    private fun fusedUpdates(): Flow<Location> = callbackFlow {
        if (!isLocationEnabled()) {
            close(IllegalStateException("Location is switched off"))
            return@callbackFlow
        }
        val client = LocationServices.getFusedLocationProviderClient(appContext)
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
            .setMinUpdateIntervalMillis(500L)
            .setWaitForAccurateLocation(false)
            .build()
        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.locations.forEach { trySend(it) }
            }

            override fun onLocationAvailability(availability: LocationAvailability) {
                // Location switched off while walking: say so instead of waiting forever.
                if (!availability.isLocationAvailable && !isLocationEnabled()) {
                    close(IllegalStateException("Location was switched off"))
                }
            }
        }
        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
            .addOnFailureListener { close(it) }
        awaitClose { client.removeLocationUpdates(callback) }
    }

    @SuppressLint("MissingPermission")
    private fun platformUpdates(): Flow<Location> = callbackFlow {
        val manager = appContext.getSystemService<LocationManager>()
        if (manager == null || !runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
            close(IllegalStateException("GPS is switched off"))
            return@callbackFlow
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                trySend(location)
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) {
                if (provider == LocationManager.GPS_PROVIDER) close(IllegalStateException("GPS was switched off"))
            }
        }
        runCatching {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, Looper.getMainLooper())
        }.onFailure { close(it) }
        if (runCatching { manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
            runCatching {
                manager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5_000L, 0f, listener, Looper.getMainLooper())
            }
        }
        awaitClose { manager.removeUpdates(listener) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun currentLocation(manager: LocationManager, provider: String): Location? =
        withTimeoutOrNull(CURRENT_LOCATION_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val signal = CancellationSignal()
                cont.invokeOnCancellation { signal.cancel() }
                runCatching {
                    LocationManagerCompat.getCurrentLocation(
                        manager, provider, signal, ContextCompat.getMainExecutor(appContext)
                    ) { location -> if (cont.isActive) cont.resume(location) }
                }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        }

    /** First fix any of [providers] delivers after this call. Keeps them on until then. */
    @SuppressLint("MissingPermission")
    private suspend fun liveUpdate(manager: LocationManager, providers: List<String>): Location? =
        suspendCancellableCoroutine { cont ->
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (cont.isActive) {
                        manager.removeUpdates(this)
                        cont.resume(location)
                    }
                }

                // Required on API < 30, where these aren't default methods.
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
            }
            cont.invokeOnCancellation { manager.removeUpdates(listener) }
            providers.forEach { provider ->
                runCatching { manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper()) }
            }
        }

    /** Age on the boot clock, so a wrong wall-clock or a mis-stamped fix can't pass as fresh. */
    private fun isRecent(location: Location): Boolean {
        val ageMs = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000
        return ageMs in 0..MAX_FIX_AGE_MS
    }

    private companion object {
        const val FRESH_FIX_TIMEOUT_MS = 8_000L
        const val CURRENT_LOCATION_TIMEOUT_MS = 3_000L
        const val MAX_FIX_AGE_MS = 2 * 60 * 1000L
        const val FUSED = "fused"
        val PREFERRED_PROVIDERS = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, FUSED)
    }
}
