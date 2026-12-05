package com.cornguard.app.di

import android.content.Context
import android.provider.Settings
import com.cornguard.app.data.local.ProfileAreaStore
import com.cornguard.app.data.local.db.AppDatabase
import com.cornguard.app.data.local.TreatmentGuideSyncMarker
import com.cornguard.app.data.repository.AdminRepository
import com.cornguard.app.data.repository.AuthRepository
import com.cornguard.app.data.repository.CommunityRepository
import com.cornguard.app.data.repository.DiagnosisHistoryRepository
import com.cornguard.app.data.repository.DiagnosisSharingRepository
import com.cornguard.app.data.repository.DiseaseReferenceRepository
import com.cornguard.app.data.repository.FarmRepository
import com.cornguard.app.data.repository.TreatmentGuideSync
import com.cornguard.app.data.repository.GisRepository
import com.cornguard.app.data.repository.NotificationRepository
import com.cornguard.app.data.repository.UserFarmRepository
import com.cornguard.app.BuildConfig
import com.cornguard.app.data.remote.convex.ConvexBackend
import com.cornguard.app.data.repository.convex.ConvexAdminRepository
import com.cornguard.app.data.repository.convex.ConvexAuthRepository
import com.cornguard.app.data.repository.convex.ConvexCommunityRepository
import com.cornguard.app.data.repository.convex.ConvexDiagnosisSharingRepository
import com.cornguard.app.data.repository.convex.ConvexGisRepository
import com.cornguard.app.data.repository.convex.ConvexNotificationRepository
import com.cornguard.app.data.repository.convex.ConvexUserFarmRepository
import com.cornguard.app.data.repository.convex.observeTreatmentGuides
import com.cornguard.app.data.sync.FarmSync
import com.cornguard.app.data.sync.ShareQueue
import com.cornguard.app.data.repository.local.LocalDiagnosisHistoryRepository
import com.cornguard.app.data.repository.local.LocalDiseaseReferenceRepository
import com.cornguard.app.location.BarangayResolver
import com.cornguard.app.location.PhPlaces
import com.cornguard.app.location.PlaceLookup
import com.cornguard.app.location.LocationHelper
import com.cornguard.app.model.CornGate
import com.cornguard.app.model.CornLeafClassifier
import com.cornguard.app.model.PlaceholderCornLeafClassifier
import com.cornguard.app.model.TfliteCornGate
import com.cornguard.app.model.TfliteCornLeafClassifier
import com.cornguard.app.permissions.PermissionManager
import com.cornguard.app.util.ConnectivityObserver
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Manual, process-lifetime service locator. CORNGUARD does not use a DI framework in Sprint 0 —
 * the module surface is small enough that a framework would be scope beyond what Sprint 0 asks
 * for (claude/05_DEVELOPMENT_PLAN.md). Every dependency exposed here is behind an interface so a
 * framework can be introduced later without touching call sites.
 *
 * Must be initialized once, from [com.cornguard.app.CornGuardApplication.onCreate].
 */
object ServiceLocator {

    private lateinit var appContext: Context

    private val database: AppDatabase by lazy { AppDatabase.getInstance(appContext) }

    val diagnosisHistoryRepository: DiagnosisHistoryRepository by lazy {
        LocalDiagnosisHistoryRepository(database.diagnosisRecordDao())
    }

    val diseaseReferenceRepository: DiseaseReferenceRepository by lazy {
        LocalDiseaseReferenceRepository(database.diseaseReferenceDao())
    }

    /**
     * Real inference with the bundled trained model when `assets/model.tflite` +
     * `assets/labels.json` are present (see [TfliteCornLeafClassifier.isAvailable]), falling back
     * to [PlaceholderCornLeafClassifier] on a dev build without them — never a silent fake result.
     */
    val cornLeafClassifier: CornLeafClassifier by lazy {
        if (TfliteCornLeafClassifier.isAvailable(appContext)) {
            TfliteCornLeafClassifier(appContext)
        } else {
            PlaceholderCornLeafClassifier()
        }
    }

    /**
     * Corn / not-corn check that runs before [cornLeafClassifier] on every scan (see [CornGate]).
     * Null on a dev build without `assets/corn_gate.tflite`; scans then run ungated.
     */
    val cornGate: CornGate? by lazy {
        if (TfliteCornGate.isAvailable(appContext)) TfliteCornGate(appContext) else null
    }

    val permissionManager: PermissionManager by lazy { PermissionManager(appContext) }

    val connectivityObserver: ConnectivityObserver by lazy { ConnectivityObserver(appContext) }

    val locationHelper: LocationHelper by lazy { LocationHelper(appContext) }

    /** GPS → barangay over the bundled Bukidnon boundaries (parsed once, ~430 KB). */
    val barangayResolver: BarangayResolver by lazy {
        BarangayResolver(appContext.assets.open(BarangayResolver.ASSET_PATH).bufferedReader().use { it.readText() })
    }

    /** Every barangay in the Philippines, for the area fields' type-ahead list (~500 KB). */
    val phPlaces: PhPlaces by lazy {
        PhPlaces(appContext.assets.open(PhPlaces.ASSET_PATH).bufferedReader().use { it.readText() })
    }

    /** Online place names for a farm outside Bukidnon (OpenStreetMap reverse lookup). */
    val placeLookup: PlaceLookup by lazy { PlaceLookup() }

    // Online-only, backed by Convex (backend/convex). Never called from the offline scan path —
    // claude/01_MASTER_DEVELOPMENT_CONTEXT.md's Project Principle. One Convex connection serves
    // every repository below; its URL comes from BuildConfig.CONVEX_URL (android/local.properties).
    private val convexBackend: ConvexBackend by lazy { ConvexBackend(appContext, BuildConfig.CONVEX_URL) }

    private val convexAuthRepository: ConvexAuthRepository by lazy {
        ConvexAuthRepository(appContext, convexBackend)
    }

    val authRepository: AuthRepository get() = convexAuthRepository

    /** Offline copy of each account's Settings area — what the Scan screen files scans under. */
    val profileAreaStore: ProfileAreaStore by lazy { ProfileAreaStore(appContext) }

    val userFarmRepository: UserFarmRepository by lazy {
        ConvexUserFarmRepository(convexBackend.client, profileAreaStore)
    }

    val diagnosisSharingRepository: DiagnosisSharingRepository by lazy {
        ConvexDiagnosisSharingRepository(convexBackend.client, convexBackend.uploader)
    }

    /**
     * My Farms, kept on the phone with their GPS-walked boundaries so recording a farm and scanning
     * at it work offline; [farmSync] uploads and downloads them when online.
     */
    val farmRepository: FarmRepository by lazy {
        FarmRepository(database.farmDao()) { userFarmRepository }
    }

    private val farmSync: FarmSync by lazy {
        FarmSync(
            sync = { uid -> farmRepository.sync(uid) { shareQueue.kick() } },
            localChanges = farmRepository.localChanges,
            signedInUid = authRepository.observeAuthState().map { it?.uid },
            online = connectivityObserver.observe(),
        )
    }

    /** Sends scans the farmer chose to share while offline, once online (data.sync.ShareQueue). */
    val shareQueue: ShareQueue by lazy {
        ShareQueue(
            history = diagnosisHistoryRepository,
            // A scan holds the phone's farm id; a farm still waiting to upload makes this retry later.
            share = { record, uid ->
                // Taken away from every farm: uploaded as the farmer's record only, with no farm.
                val farmId = if (record.outsideFarm) null else record.farmId?.let { farmRepository.cloudIdFor(it) }
                diagnosisSharingRepository.shareScan(record, uid, farmId)
            },
            signedInUid = authRepository.observeAuthState().map { it?.uid },
            online = connectivityObserver.observe(),
        )
    }

    val communityRepository: CommunityRepository by lazy {
        ConvexCommunityRepository(convexBackend.client, convexBackend.uploader)
    }

    // Area topics are still plain FCM topics — push delivery is the only Firebase piece left.
    val gisRepository: GisRepository by lazy {
        ConvexGisRepository(convexBackend.client, FirebaseMessaging.getInstance())
    }

    val adminRepository: AdminRepository by lazy { ConvexAdminRepository(convexBackend.client) }

    val notificationRepository: NotificationRepository by lazy {
        ConvexNotificationRepository(convexBackend.client)
    }

    // Process-lifetime scope for startup-only work (seeding, session restore). Not exposed for general use —
    // screens use viewLifecycleOwner.lifecycleScope, not this.
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Stable per-install identifier used as the `{deviceId}` half of GisRepository's
     * `{userId}-{deviceId}` device token document id (fcm-plan.md). ANDROID_ID is stable for the
     * life of the app install on API 26+ and needs no permission or persisted state of our own.
     */
    val deviceId: String by lazy {
        Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown-device"
    }

    /**
     * Each account sees only its own scans. When someone signs in, scans taken while signed out
     * become theirs, plus any ownerless scans the server says they already shared (scans saved
     * before per-account history existed). Offline, only the unshared guest scans are claimed.
     */
    private suspend fun claimGuestScansOnSignIn() {
        authRepository.observeAuthState()
            .map { it?.uid }
            .distinctUntilChanged()
            .collect { uid ->
                if (uid == null) return@collect
                // A farm walked on the Create Account form becomes this new account's.
                runCatching { farmRepository.claimUnowned(uid) }
                val ownShared = runCatching {
                    diagnosisSharingRepository.getSharedRecordsForUser(uid).map { it.recordId }
                }.getOrDefault(emptyList())
                runCatching { diagnosisHistoryRepository.claimGuestScans(uid, ownShared) }
            }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        appScope.launch {
            // Treatment guides are managed in the admin website. Before this install's first sync
            // the bundled snapshot fills the offline store; after that the server's live list does.
            val sync = TreatmentGuideSync(diseaseReferenceRepository, TreatmentGuideSyncMarker(appContext))
            val readSnapshot = {
                appContext.assets.open(TreatmentGuideSync.SNAPSHOT_ASSET).bufferedReader().use { it.readText() }
            }
            if (BuildConfig.CONVEX_URL.isNotBlank()) {
                sync.run(readSnapshot, convexBackend.client.observeTreatmentGuides())
            } else {
                sync.loadSnapshotIfNeverSynced(readSnapshot)
            }
        }
        if (BuildConfig.CONVEX_URL.isNotBlank()) {
            // Keeps a signed-in user signed in across restarts (refresh-token exchange).
            appScope.launch { runCatching { convexAuthRepository.restoreSession() } }
            appScope.launch { claimGuestScansOnSignIn() }
            shareQueue.start(appScope)
            farmSync.start(appScope)
        }
    }
}
