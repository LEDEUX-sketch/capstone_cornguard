package com.cornguard.app.permissions

import android.Manifest
import android.os.Build

/**
 * Runtime permissions used by CORNGUARD, mapped to their platform manifest string(s). Grouped by
 * the offline/online boundary they belong to (claude/02_PROJECT_CONTEXT.md) so each screen only
 * ever requests what its own feature needs.
 */
enum class AppPermission(val manifestPermissions: List<String>) {

    /** Scan Corn Leaf — camera capture. Offline core. */
    CAMERA(listOf(Manifest.permission.CAMERA)),

    /**
     * GPS for walking a farm boundary and stamping where each scan was taken, plus nearby-report/GIS
     * queries. Required for a signed-in farmer's scans (every saved scan carries its place; GPS works
     * offline); guests scan without it, and nothing of theirs is saved.
     */
    LOCATION(
        listOf(
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
    ),

    /** Outbreak/community push notifications. Required at runtime on API 33+ only. */
    NOTIFICATIONS(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyList()
        }
    );
}
