package com.cornguard.app.ui.profile

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cornguard.app.di.ServiceLocator
import com.cornguard.app.location.Area
import com.cornguard.app.location.BoundaryRecording
import com.cornguard.app.location.FarmGeometry
import com.cornguard.app.location.GeoPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class BoundaryPhase { READY, RECORDING, STOPPED, SAVED }

data class BoundaryUiState(
    val phase: BoundaryPhase = BoundaryPhase.READY,
    val points: List<GeoPoint> = emptyList(),
    /** Latest fix (kept as a point or not) and its accuracy in metres. */
    val position: GeoPoint? = null,
    val accuracyM: Float? = null,
    /**
     * The latest fix came from GPS or Google's fused location (LocationHelper.isPreciseSource). False =
     * only a rough Wi-Fi / mobile-network position so far, shown on the map but never kept as a point.
     */
    val satellite: Boolean = false,
    /** No satellite fix after [FarmBoundaryViewModel.SLOW_GPS_MS]: tell the farmer to go outside. */
    val slowGps: Boolean = false,
    val walkedM: Double = 0.0,
    val areaSqM: Double = 0.0,
    val gapToStartM: Double = 0.0,
    /** Set once stopped: why it can't be saved, or null. */
    val problem: BoundaryRecording.Problem? = null,
    /**
     * Where the stopped boundary's middle is, filled in once after Stop: the Bukidnon barangay it
     * lies in (offline), or elsewhere an online lookup ([com.cornguard.app.location.PlaceLookup]).
     * Null while looking up. The farmer can correct it ([chooseArea]) before saving.
     */
    val area: Area? = null,
    /** The online lookup found nothing (offline, or no place name): the farmer types the area. */
    val areaNotFound: Boolean = false,
    val resolving: Boolean = false,
    val saving: Boolean = false,
    val gpsFailed: Boolean = false,
    val saveFailed: Boolean = false,
)

/**
 * Walks a farm boundary with GPS: [start] keeps the GPS on and adds a point every few metres
 * ([BoundaryRecording]); [stop] closes it and works out where it is (offline inside Bukidnon, online elsewhere);
 * [save] stores it on the phone (FarmRepository), from where it uploads once online. Lives in a
 * ViewModel so a screen rotation doesn't drop the walk.
 */
class FarmBoundaryViewModel : ViewModel() {

    private val recording = BoundaryRecording()
    private var gpsJob: Job? = null

    private val _state = MutableStateFlow(BoundaryUiState())
    val state: StateFlow<BoundaryUiState> = _state.asStateFlow()

    /** Caller has checked the location permission and that location is switched on. */
    fun start() {
        recording.reset()
        _state.value = BoundaryUiState(phase = BoundaryPhase.RECORDING)
        listenToGps()
    }

    /** Before Start, shows where the farmer is and how good the GPS is (no points are kept). */
    fun preview() {
        if (gpsJob?.isActive == true) return
        listenToGps()
    }

    private fun listenToGps() {
        gpsJob?.cancel()
        gpsJob = viewModelScope.launch {
            var lastSatelliteAt = 0L
            val slowTimer = launch {
                delay(SLOW_GPS_MS)
                _state.update { if (!it.satellite) it.copy(slowGps = true) else it }
            }
            ServiceLocator.locationHelper.gpsUpdates()
                .catch {
                    slowTimer.cancel()
                    _state.update { it.copy(gpsFailed = true) }
                }
                .collect { fix ->
                    val satellite = ServiceLocator.locationHelper.isPreciseSource(fix)
                    val now = SystemClock.elapsedRealtime()
                    if (satellite) {
                        lastSatelliteAt = now
                        slowTimer.cancel()
                    } else if (lastSatelliteAt != 0L && now - lastSatelliteAt < SATELLITE_HOLD_MS) {
                        return@collect // satellites are working: don't flicker to the rough position
                    }
                    val point = GeoPoint(fix.latitude, fix.longitude)
                    val accuracy = if (fix.hasAccuracy()) fix.accuracy else null
                    // Only GPS/fused fixes become boundary points (if accurate enough); network-only ones never.
                    if (satellite && _state.value.phase == BoundaryPhase.RECORDING) recording.offer(point, accuracy)
                    _state.update {
                        it.copy(
                            position = point,
                            accuracyM = accuracy,
                            satellite = satellite,
                            slowGps = if (satellite) false else it.slowGps,
                            gpsFailed = false,
                            points = if (it.phase == BoundaryPhase.RECORDING) recording.points else it.points,
                            walkedM = if (it.phase == BoundaryPhase.RECORDING) recording.walkedM() else it.walkedM,
                            areaSqM = if (it.phase == BoundaryPhase.RECORDING) recording.areaSqM() else it.areaSqM,
                        )
                    }
                }
        }
    }

    fun stop() {
        if (_state.value.phase != BoundaryPhase.RECORDING) return
        gpsJob?.cancel()
        // Saved and shown from here on: the smoothed, simplified outline (raw fixes were only for the live line).
        val points = recording.cleaned()
        val problem = recording.problem()
        _state.update {
            it.copy(
                phase = BoundaryPhase.STOPPED,
                points = points,
                walkedM = recording.walkedM(),
                areaSqM = FarmGeometry.areaSqM(points),
                gapToStartM = recording.gapToStartM(),
                problem = problem,
                resolving = problem == null,
            )
        }
        if (problem != null) return
        viewModelScope.launch {
            val middle = FarmGeometry.centroid(points)
            val inBukidnon = withContext(Dispatchers.Default) {
                ServiceLocator.barangayResolver.resolve(middle.lat, middle.lng)
            }
            // Online names are snapped to the bundled list's spelling when they match a listed place.
            val area = inBukidnon?.let { Area(it.name, it.municipality, it.province) }
                ?: ServiceLocator.placeLookup.reverse(middle.lat, middle.lng)?.let { found ->
                    withContext(Dispatchers.Default) { ServiceLocator.phPlaces.match(found)?.area } ?: found
                }
            _state.update {
                if (it.phase != BoundaryPhase.STOPPED) it
                else it.copy(area = area ?: Area("", "", ""), areaNotFound = area == null, resolving = false)
            }
        }
    }

    /** The farmer's correction of the farm's barangay / municipality / province (typed or picked). */
    fun chooseArea(area: Area) {
        _state.update { if (it.phase == BoundaryPhase.STOPPED && !it.resolving) it.copy(area = area) else it }
    }

    /** Throws the walk away (Start over). */
    fun reset() {
        gpsJob?.cancel()
        recording.reset()
        _state.value = BoundaryUiState()
        preview()
    }

    /** [ownerUid] null = recorded on the Create Account form, for the account being made. */
    fun save(ownerUid: String?, name: String) {
        val current = _state.value
        val area = current.area?.let { Area(it.barangay.trim(), it.municipality.trim(), it.province.trim()) } ?: return
        if (!area.isComplete) return
        if (current.phase != BoundaryPhase.STOPPED || current.problem != null || current.saving) return
        _state.update { it.copy(saving = true, saveFailed = false) }
        viewModelScope.launch {
            val result = runCatching {
                ServiceLocator.farmRepository.recordFarm(ownerUid, name, area, current.points)
            }
            _state.update {
                if (result.isSuccess) it.copy(saving = false, phase = BoundaryPhase.SAVED)
                else it.copy(saving = false, saveFailed = true)
            }
        }
    }

    override fun onCleared() {
        gpsJob?.cancel()
    }

    companion object {
        /** Without a satellite fix for this long, the screen tells the farmer to go outside. */
        const val SLOW_GPS_MS = 20_000L
        /** After a satellite fix, rough network positions are ignored for this long. */
        const val SATELLITE_HOLD_MS = 10_000L
    }
}
