package com.cornguard.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Local persistence for `LocalDiagnosisRecord` (claude/08_DATA_AND_INTEGRATION_CONTRACT.md).
 * `local_id` is a stable local-only key; a cloud sync must never overwrite it — the synced
 * record's remote id is kept separately in [cloudRecordId]
 * (claude/04_DEVELOPMENT_RULES.md #16).
 *
 * A scan is private/local by default: [sharedToCloud] starts `false` and [cloudRecordId] starts
 * `null` until the farmer explicitly shares it (D-11).
 */
@Entity(tableName = "diagnosis_records")
data class DiagnosisRecordEntity(
    @PrimaryKey(autoGenerate = true)
    val localId: Long = 0,

    /** Nullable: a scan can be performed before/without a cloud identity being available. */
    val userId: String?,

    /**
     * The farm (FarmEntity.localId) the photo was taken at — inside its walked boundary or within
     * ScanFragment.NEAR_FARM_M of it. Older scans may hold the server's farm id instead (also
     * resolved by FarmRepository.cloudIdFor). Null = taken away from every farm, or a legacy scan.
     */
    val farmId: String?,

    val diseaseCode: String,
    val displayLabel: String,

    /** 0.0–1.0, not 0–100 — see the Conventions section of claude/08_DATA_AND_INTEGRATION_CONTRACT.md. */
    val confidence: Float,

    val imageUriOrLocalPath: String,

    /** Epoch millis, UTC. */
    val capturedAt: Long,

    val latitude: Double?,
    val longitude: Double?,
    val barangay: String?,
    val municipality: String?,

    /** Not hardcoded to Bukidnon — records can exist elsewhere (claude/08_DATA_AND_INTEGRATION_CONTRACT.md). */
    val province: String?,

    val modelVersion: String,
    val sharedToCloud: Boolean = false,
    val cloudRecordId: String? = null,

    /**
     * When the farmer chose "Share" while it couldn't be sent (offline), epoch millis; null = not
     * waiting. Still an explicit, opt-in share (D-11): data.sync.ShareQueue only sends scans the
     * farmer asked to share, and clears this once [sharedToCloud] is set or they cancel.
     */
    val shareQueuedAt: Long? = null,

    /** Why the last automatic share attempt failed (shown on the result sheet); null = none yet. */
    val shareLastError: String? = null,

    /**
     * Taken farther than ScanFragment.NEAR_FARM_M from every farm the farmer recorded. It can be
     * uploaded as the farmer's own record, but never shared to the Community / Outbreak Map: it isn't
     * from their farm (the server enforces this too).
     */
    @ColumnInfo(defaultValue = "0")
    val outsideFarm: Boolean = false
) {
    /** Waiting in the offline share queue. */
    val isShareQueued: Boolean get() = shareQueuedAt != null && !sharedToCloud
}
