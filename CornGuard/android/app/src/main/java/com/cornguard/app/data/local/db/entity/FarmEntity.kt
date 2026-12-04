package com.cornguard.app.data.local.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A farm on this phone (My Farms), with the boundary the farmer walked with GPS. Saved here first so
 * recording a farm and scanning at it work offline; data.sync.FarmSync uploads it when online.
 *
 * [ownerUid] is null for a farm recorded on the Create Account form before the account existed; it
 * goes to the account that signs in next (like guest scans).
 */
@Entity(tableName = "farms", indices = [Index("ownerUid"), Index("cloudFarmId")])
data class FarmEntity(
    /** Random UUID made on the phone; also sent as the backend's `clientId`, so uploads never duplicate. */
    @PrimaryKey val localId: String,
    val ownerUid: String?,
    val cloudFarmId: String? = null,
    val name: String,
    val barangay: String,
    val municipality: String,
    val province: String,
    val latitude: Double,
    val longitude: Double,
    /** `[[lat,lng],…]`; null for an older pin-only farm downloaded from the server. */
    val boundaryJson: String?,
    val areaSqM: Double?,
    /** Epoch millis the boundary was walked. */
    val recordedAt: Long,
    /** [SYNC_PENDING], [SYNC_DONE] or [SYNC_DELETE]. */
    val syncState: String,
    val syncError: String? = null
) {
    companion object {
        /** Waiting to be uploaded. */
        const val SYNC_PENDING = "pending"
        /** Same as on the server. */
        const val SYNC_DONE = "synced"
        /** Removed by the farmer; waiting to be removed on the server too (hidden meanwhile). */
        const val SYNC_DELETE = "delete"
    }
}
