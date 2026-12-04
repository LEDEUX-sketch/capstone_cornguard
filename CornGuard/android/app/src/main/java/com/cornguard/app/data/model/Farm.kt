package com.cornguard.app.data.model

import com.cornguard.app.location.GeoPoint

/**
 * One of a farmer's farms (My Farms). Provisional per D-03
 * (claude/03_SOURCE_ALIGNMENT_AND_DECISION_GATES.md) — a user having more than one Farm is
 * structurally supported, not assumed away.
 *
 * Farms live on the phone first (data.local.db.entity.FarmEntity) so they can be recorded and used
 * for scanning offline; [cloudFarmId] is set once data.sync.FarmSync has uploaded it.
 */
data class Farm(
    /** Stable on-phone id; what a scan's `farmId` refers to. */
    val farmId: String,
    val ownerUserId: String?,
    val farmNameOrLabel: String,
    val barangay: String,
    val municipality: String,
    val province: String,
    /** The middle of the boundary (or the pin, for an older pin-only farm). */
    val latitude: Double?,
    val longitude: Double?,
    /** The edge walked with GPS; null for an older pin-only farm, which can't be scanned at. */
    val boundary: List<GeoPoint>? = null,
    val areaSqM: Double? = null,
    val recordedAt: Long? = null,
    /** The server's id once uploaded; null while it waits to be sent. */
    val cloudFarmId: String? = null,
    /** Why the last upload failed, if it did. */
    val syncError: String? = null
) {
    val hasBoundary: Boolean get() = (boundary?.size ?: 0) >= 3
    val isUploaded: Boolean get() = cloudFarmId != null
}
