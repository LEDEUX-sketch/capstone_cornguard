package com.cornguard.app.data.repository.convex

import com.cornguard.app.data.local.ProfileAreaStore
import com.cornguard.app.data.model.Farm
import com.cornguard.app.data.model.UserProfile
import com.cornguard.app.data.remote.convex.CornGuardConvexClient
import com.cornguard.app.data.remote.convex.FarmDto
import com.cornguard.app.data.remote.convex.UserDto
import com.cornguard.app.data.remote.convex.convexArgs
import com.cornguard.app.data.remote.convex.execute
import com.cornguard.app.data.remote.convex.observe
import com.cornguard.app.data.remote.convex.queryOnce
import com.cornguard.app.data.repository.UserFarmRepository
import com.cornguard.app.location.GeoPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Profiles and farms in Convex (`users`, `farms` tables). The backend always acts on the signed-in
 * user for writes, so the `uid`/`ownerUserId` parameters here only select what to read.
 * Every profile read or write also refreshes [areaStore], the offline copy of the Settings area.
 */
class ConvexUserFarmRepository(
    private val client: CornGuardConvexClient,
    private val areaStore: ProfileAreaStore
) : UserFarmRepository {

    override suspend fun createUserProfile(
        uid: String,
        displayName: String,
        barangay: String,
        municipality: String,
        province: String
    ) {
        client.execute(
            "users:createProfile",
            convexArgs(
                "displayName" to displayName,
                "barangay" to barangay,
                "municipality" to municipality,
                "province" to province
            )
        )
        areaStore.put(uid, barangay, municipality, province)
    }

    override suspend fun getUserProfile(uid: String): UserProfile? =
        client.queryOnce<UserDto?>("users:get", convexArgs("userId" to uid))?.toUserProfile()
            ?.also { areaStore.put(it.userId, it.barangay, it.municipality, it.province) }

    override fun observeUserProfile(uid: String): Flow<UserProfile?> =
        client.observe<UserDto?>("users:get", convexArgs("userId" to uid), fallback = null)
            .map { dto -> dto?.toUserProfile()?.also { areaStore.put(it.userId, it.barangay, it.municipality, it.province) } }

    /**
     * Accepts the former Firestore field names (`display_name`, `mobile_number`) as well as the
     * Convex ones. Only profile fields are editable; anything else is rejected.
     */
    override suspend fun completeOnboarding() {
        client.execute("users:completeOnboarding", convexArgs())
    }

    override suspend fun updateUserProfile(uid: String, fields: Map<String, Any>) {
        val args = fields.entries.associate { (key, value) ->
            val field = PROFILE_FIELDS[key] ?: throw IllegalArgumentException("Field '$key' can't be edited")
            field to value
        }
        client.execute("users:update", convexArgs(*args.toList().toTypedArray()))
        areaStore.put(uid, args["barangay"] as? String, args["municipality"] as? String, args["province"] as? String)
    }

    override suspend fun createFarm(
        ownerUserId: String,
        farmNameOrLabel: String,
        barangay: String,
        municipality: String,
        province: String,
        latitude: Double?,
        longitude: Double?,
        clientId: String?,
        boundary: List<GeoPoint>?,
        areaSqM: Double?,
        recordedAt: Long?
    ): String = client.mutation<String>(
        "users:createFarm",
        convexArgs(
            "name" to farmNameOrLabel,
            "barangay" to barangay,
            "municipality" to municipality,
            "province" to province,
            "latitude" to latitude,
            "longitude" to longitude,
            "clientId" to clientId,
            "boundary" to boundary?.map { mapOf("lat" to it.lat, "lng" to it.lng) },
            "areaSqM" to areaSqM,
            "recordedAt" to recordedAt
        )
    )

    override suspend fun deleteFarm(farmId: String) {
        client.execute("users:deleteFarm", convexArgs("farmId" to farmId))
    }

    override suspend fun getFarmsForUser(uid: String): List<Farm> =
        client.queryOnce<List<FarmDto>>("users:farmsForUser", convexArgs("userId" to uid)).map { it.toFarm() }

    override fun observeFarmsForUser(uid: String): Flow<List<Farm>> =
        client.observe<List<FarmDto>>("users:farmsForUser", convexArgs("userId" to uid), fallback = emptyList())
            .map { farms -> farms.map { it.toFarm() } }

    private fun UserDto.toUserProfile(): UserProfile? = displayName?.let { name ->
        UserProfile(
            userId = userId,
            displayName = name,
            email = email,
            mobileNumber = mobileNumber,
            barangay = barangay,
            municipality = municipality,
            province = province,
            farmIds = farmIds,
            isFresh = onboardingStatus == "fresh"
        )
    }

    /**
     * [Farm.farmId] is the phone's id: the [FarmDto.clientId] the farm was uploaded with, or the
     * server id for a farm saved before boundaries (so scans that stored a server id still match).
     */
    private fun FarmDto.toFarm() = Farm(
        farmId = clientId ?: farmId,
        ownerUserId = ownerUserId,
        farmNameOrLabel = name,
        barangay = barangay,
        municipality = municipality,
        province = province,
        latitude = latitude,
        longitude = longitude,
        boundary = boundary?.map { GeoPoint(it.lat, it.lng) },
        areaSqM = areaSqM,
        recordedAt = recordedAt?.toLong(),
        cloudFarmId = farmId
    )

    private companion object {
        val PROFILE_FIELDS = mapOf(
            "display_name" to "displayName", "displayName" to "displayName",
            "mobile_number" to "mobileNumber", "mobileNumber" to "mobileNumber",
            "barangay" to "barangay", "municipality" to "municipality", "province" to "province"
        )
    }
}
