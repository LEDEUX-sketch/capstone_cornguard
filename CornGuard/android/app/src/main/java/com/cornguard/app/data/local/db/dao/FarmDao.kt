package com.cornguard.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.cornguard.app.data.local.db.entity.FarmEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FarmDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(farm: FarmEntity)

    /** [uid]'s farms, oldest first, without those waiting to be removed. */
    @Query("SELECT * FROM farms WHERE ownerUid IS :uid AND syncState != 'delete' ORDER BY recordedAt ASC")
    fun observeForOwner(uid: String?): Flow<List<FarmEntity>>

    @Query("SELECT * FROM farms WHERE ownerUid IS :uid AND syncState != 'delete' ORDER BY recordedAt ASC")
    suspend fun getForOwner(uid: String?): List<FarmEntity>

    /** Everything of [uid]'s, including farms waiting to be removed (for syncing). */
    @Query("SELECT * FROM farms WHERE ownerUid = :uid")
    suspend fun getAllForSync(uid: String): List<FarmEntity>

    @Query("SELECT * FROM farms WHERE localId = :localId")
    suspend fun getById(localId: String): FarmEntity?

    @Query("UPDATE farms SET cloudFarmId = :cloudFarmId, syncState = 'synced', syncError = NULL WHERE localId = :localId")
    suspend fun markUploaded(localId: String, cloudFarmId: String)

    @Query("UPDATE farms SET syncError = :error WHERE localId = :localId")
    suspend fun setSyncError(localId: String, error: String?)

    @Query("UPDATE farms SET syncState = 'delete' WHERE localId = :localId")
    suspend fun markForDelete(localId: String)

    @Query("DELETE FROM farms WHERE localId = :localId")
    suspend fun delete(localId: String)

    /** Farms recorded on the Create Account form go to the account that signs in next. */
    @Query("UPDATE farms SET ownerUid = :uid WHERE ownerUid IS NULL")
    suspend fun claimUnowned(uid: String): Int

    @Query("SELECT COUNT(*) FROM farms WHERE ownerUid IS NULL")
    fun observeUnownedCount(): Flow<Int>
}
