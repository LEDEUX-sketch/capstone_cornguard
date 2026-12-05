package com.cornguard.app.permissions

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.cornguard.app.R
import com.cornguard.app.di.ServiceLocator
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Gets a screen ready to walk a farm boundary: *precise* location allowed and location (GPS) on.
 * Farmers didn't know the app needed this until the system prompt appeared mid-walk, so every
 * step explains itself first:
 *
 * 1. Not allowed yet → a short dialog says why, then the system prompt.
 * 2. Denied, or only "Approximate" chosen → says Precise is needed and offers to ask again.
 * 3. Denied with "Don't ask again" (the system prompt no longer shows) → offers the app's Settings page.
 * 4. Allowed but location is off → offers the phone's Location settings.
 *
 * Create it as a Fragment property (it registers an Activity Result launcher, which must happen
 * before the Fragment starts). [request] runs `onReady` only once everything is in place.
 */
class LocationAccessGate(private val fragment: Fragment) {

    private var onReady: (() -> Unit)? = null

    private val launcher = fragment.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val ready = onReady ?: return@registerForActivityResult
        when {
            hasPreciseLocation() -> request(ready)
            // The system no longer shows its prompt: only Settings can change it now.
            !fragment.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) -> showSettingsDialog()
            else -> showDeniedDialog(ready)
        }
    }

    fun hasPreciseLocation() = ServiceLocator.permissionManager.isGranted(AppPermission.LOCATION)

    fun request(onReady: () -> Unit) {
        this.onReady = onReady
        if (!fragment.isAdded) return
        when {
            !hasPreciseLocation() -> showRationale()
            !ServiceLocator.locationHelper.isLocationEnabled() -> showLocationOffDialog()
            else -> {
                this.onReady = null
                onReady()
            }
        }
    }

    private fun askSystem() = launcher.launch(AppPermission.LOCATION.manifestPermissions.toTypedArray())

    private fun showRationale() {
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(R.string.location_gate_title)
            .setMessage(R.string.location_gate_message)
            .setPositiveButton(R.string.location_gate_continue) { _, _ -> askSystem() }
            .setNegativeButton(R.string.location_gate_not_now, null)
            .show()
    }

    private fun showDeniedDialog(ready: () -> Unit) {
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(R.string.location_gate_denied_title)
            .setMessage(R.string.location_gate_denied_message)
            .setPositiveButton(R.string.location_gate_try_again) { _, _ -> onReady = ready; askSystem() }
            .setNegativeButton(R.string.location_gate_not_now, null)
            .show()
    }

    private fun showSettingsDialog() {
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(R.string.location_gate_denied_title)
            .setMessage(R.string.location_gate_settings_message)
            .setPositiveButton(R.string.location_gate_open_settings) { _, _ ->
                val context = fragment.requireContext()
                fragment.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                )
            }
            .setNegativeButton(R.string.location_gate_not_now, null)
            .show()
    }

    private fun showLocationOffDialog() {
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(R.string.location_gate_off_title)
            .setMessage(R.string.location_gate_off_message)
            .setPositiveButton(R.string.location_gate_turn_on) { _, _ ->
                fragment.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
            .setNegativeButton(R.string.location_gate_not_now, null)
            .show()
    }
}
