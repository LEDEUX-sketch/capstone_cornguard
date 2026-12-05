package com.cornguard.app.data.repository

import com.cornguard.app.data.local.db.dao.FarmDao
import com.cornguard.app.data.local.db.entity.FarmEntity
import com.cornguard.app.data.model.Farm
import com.cornguard.app.data.remote.convex.convexRejectionMessage
import com.cornguard.app.location.Area
import com.cornguard.app.location.FarmGeometry
import com.cornguard.app.location.GeoPoint
import com.cornguard.app.ui.common.runCatchingCancellable
import java.util.UUID
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A farm saved on the phone hasn't reached the server yet, so a scan from it can't be shared yet. */
class FarmNotUploadedException : IllegalStateException("The farm boundary is still waiting to upload.")

/**
 * My Farms, phone first. A farm is recorded by walking its boundary with GPS (works offline), saved
 * in Room ([FarmDao]) and used for scanning right away; [sync] uploads new farms, sends removals and
 * downloads farms saved on another phone once online (run by data.sync.FarmSync).
 *
 * [remote] is only called from [sync]; it is a function so the Convex connection is created only when
 * the app has a backend configured.
 */
class FarmRepository(
    private val dao: FarmDao,
    private val remote: () -> UserFarmRepository,
) {

    private val _localChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Fires when a farm is recorded, claimed or removed on the phone, so the sync can run now. */
    val localChanges: SharedFlow<Unit> = _localChanges

    fun observeFarms(uid: String?): Flow<List<Farm>> = dao.observeForOwner(uid).map { list -> list.map { it.toFarm() } }

    suspend fun getFarms(uid: String?): List<Farm> = dao.getForOwner(uid).map { it.toFarm() }

    suspend fun getFarm(farmId: String): Farm? = dao.getById(farmId)?.toFarm()

    /** Farms recorded on the Create Account form, still waiting for the new account. */
    fun observeUnownedCount(): Flow<Int> = dao.observeUnownedCount()

    /**
     * Saves a walked boundary as a new farm. [ownerUid] null = recorded before the account exists
     * (Create Account form); [claimUnowned] gives it to the next account that signs in.
     */
    suspend fun recordFarm(
        ownerUid: String?,
        name: String,
        area: Area,
        boundary: List<GeoPoint>,
        recordedAt: Long = System.currentTimeMillis(),
    ): Farm {
        val points = FarmGeometry.thin(boundary)
        require(points.size >= 3) { "A farm boundary needs at least 3 points" }
        val middle = FarmGeometry.centroid(points)
        val entity = FarmEntity(
            localId = UUID.randomUUID().toString(),
            ownerUid = ownerUid,
            name = name.trim(),
            barangay = area.barangay.trim(),
            municipality = area.municipality.trim(),
            province = area.province.trim(),
            latitude = middle.lat,
            longitude = middle.lng,
            boundaryJson = encode(points),
            areaSqM = FarmGeometry.areaSqM(points),
            recordedAt = recordedAt,
            syncState = FarmEntity.SYNC_PENDING,
        )
        dao.upsert(entity)
        _localChanges.tryEmit(Unit)
        return entity.toFarm()
    }

    /** Removes a farm: at once on the phone, and on the server at the next sync. */
    suspend fun removeFarm(farmId: String) {
        val farm = dao.getById(farmId) ?: return
        if (farm.cloudFarmId == null) dao.delete(farmId) else dao.markForDelete(farmId)
        _localChanges.tryEmit(Unit)
    }

    suspend fun claimUnowned(uid: String) {
        if (dao.claimUnowned(uid) > 0) _localChanges.tryEmit(Unit)
    }

    /**
     * The server id to share a scan from [farmId] with. A scan may hold the phone id (normal) or,
     * for scans from before farms were kept on the phone, the server id itself.
     * @throws FarmNotUploadedException while the farm is still waiting to upload.
     */
    suspend fun cloudIdFor(farmId: String): String {
        val farm = dao.getById(farmId) ?: return farmId
        return farm.cloudFarmId ?: throw FarmNotUploadedException()
    }

    /** The farm [point] is nearest to (0 m = inside it), among [uid]'s farms with a walked boundary. */
    suspend fun nearestFarm(uid: String, point: GeoPoint): Pair<Farm, Double>? =
        getFarms(uid)
            .filter { it.hasBoundary }
            .map { it to FarmGeometry.distanceToBoundaryM(point, it.boundary!!) }
            .minByOrNull { it.second }

    /**
     * Brings [uid]'s farms in line with the server: sends removals and new farms, then downloads the
     * server list (farms from another phone, removals made elsewhere). Returns false if anything
     * failed, so the caller retries later. Uploads are idempotent (clientId), so retrying is safe.
     * @param onUploaded called after a farm reaches the server (queued shares from it can go now).
     */
    suspend fun sync(uid: String, onUploaded: () -> Unit = {}): Boolean {
        val api = remote()
        var allOk = true
        for (farm in dao.getAllForSync(uid)) {
            when (farm.syncState) {
                FarmEntity.SYNC_DELETE -> {
                    val cloudId = farm.cloudFarmId
                    val result = runCatchingCancellable { if (cloudId != null) api.deleteFarm(cloudId) }
                    if (result.isSuccess) dao.delete(farm.localId)
                    else { allOk = false; dao.setSyncError(farm.localId, result.errorText()) }
                }
                FarmEntity.SYNC_PENDING -> {
                    val result = runCatchingCancellable {
                        api.createFarm(
                            ownerUserId = uid,
                            farmNameOrLabel = farm.name,
                            barangay = farm.barangay,
                            municipality = farm.municipality,
                            province = farm.province,
                            latitude = farm.latitude,
                            longitude = farm.longitude,
                            clientId = farm.localId,
                            boundary = farm.boundaryJson?.let(::decode),
                            areaSqM = farm.areaSqM,
                            recordedAt = farm.recordedAt,
                        )
                    }
                    result.onSuccess { cloudId ->
                        dao.markUploaded(farm.localId, cloudId)
                        onUploaded()
                    }
                    // Only a server rejection (e.g. farm limit reached) is kept to show in My Farms; a
                    // dropped connection just stays "waiting for internet".
                    result.onFailure { allOk = false; dao.setSyncError(farm.localId, it.convexRejectionMessage()?.take(MAX_ERROR_CHARS)) }
                }
            }
        }

        val cloud = runCatchingCancellable { api.getFarmsForUser(uid) }.getOrElse { return false }
        val cloudIds = cloud.mapNotNull { it.cloudFarmId }.toSet()
        for (farm in cloud) {
            val cloudId = farm.cloudFarmId ?: continue
            val lat = farm.latitude ?: continue
            val lng = farm.longitude ?: continue
            val local = dao.getById(farm.farmId)
            if (local?.syncState == FarmEntity.SYNC_DELETE) continue
            dao.upsert(
                FarmEntity(
                    localId = farm.farmId,
                    ownerUid = uid,
                    cloudFarmId = cloudId,
                    name = farm.farmNameOrLabel,
                    barangay = farm.barangay,
                    municipality = farm.municipality,
                    province = farm.province,
                    latitude = lat,
                    longitude = lng,
                    boundaryJson = farm.boundary?.let(::encode) ?: local?.boundaryJson,
                    areaSqM = farm.areaSqM ?: local?.areaSqM,
                    recordedAt = farm.recordedAt ?: local?.recordedAt ?: 0L,
                    syncState = FarmEntity.SYNC_DONE,
                )
            )
        }
        // Uploaded before but gone from the server: removed on another phone (or by an admin).
        dao.getAllForSync(uid)
            .filter { it.syncState == FarmEntity.SYNC_DONE && it.cloudFarmId != null && it.cloudFarmId !in cloudIds }
            .forEach { dao.delete(it.localId) }
        return allOk
    }

    private fun Result<*>.errorText() = exceptionOrNull()?.message?.take(MAX_ERROR_CHARS)

    private fun FarmEntity.toFarm() = Farm(
        farmId = localId,
        ownerUserId = ownerUid,
        farmNameOrLabel = name,
        barangay = barangay,
        municipality = municipality,
        province = province,
        latitude = latitude,
        longitude = longitude,
        boundary = boundaryJson?.let(::decode),
        areaSqM = areaSqM,
        recordedAt = recordedAt,
        cloudFarmId = cloudFarmId,
        syncError = syncError,
    )

    companion object {
        private const val MAX_ERROR_CHARS = 200

        internal fun encode(points: List<GeoPoint>): String = Json.encodeToString(points.map { listOf(it.lat, it.lng) })

        internal fun decode(json: String): List<GeoPoint> =
            runCatching { Json.decodeFromString<List<List<Double>>>(json).map { GeoPoint(it[0], it[1]) } }
                .getOrDefault(emptyList())
    }
}
