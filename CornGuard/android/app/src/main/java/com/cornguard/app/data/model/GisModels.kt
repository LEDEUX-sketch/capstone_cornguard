package com.cornguard.app.data.model

/**
 * Mirrors firebase/schema/logical-schema.md's DiagnosisRecordCloud fields relevant to mapping,
 * and firebase/gis/gis-service-interface.md's MapOccurrence value type. Sourced only from
 * diagnosisRecordsCloud (verified AI scans) — see [GisRepository] for why community posts feed
 * NearbyReportSummary instead, not this.
 */
data class MapOccurrence(
    val occurrenceId: String,
    val diseaseCode: String,
    val barangay: String,
    val municipality: String,
    val occurredAt: Long,
    val verificationStatus: String
)

/** Mirrors firebase/gis/gis-service-interface.md's NearbyReportSummary — sourced from communityPosts. */
data class NearbyReportSummary(
    val postId: String,
    val diseaseTag: String,
    val barangay: String,
    val municipality: String,
    val createdAt: Long,
    val verificationStatus: String
)

/**
 * Outbreak level for one barangay + municipality + disease over the last 7 days, compared with the
 * barangay's own weekly baseline (backend/convex/barangayStats.ts). Colours the heatmap's dots.
 */
data class BarangayStat(
    val barangay: String,
    val municipality: String,
    val diseaseCode: String,
    /** "mild", "moderate" or "severe" (always "mild" while [monitoringStatus] is "collecting"). */
    val severityTier: String,
    /** The level as calculated, before admin validation (equals [severityTier] once confirmed). */
    val computedTier: String = severityTier,
    /**
     * "pending" = the level went up and is waiting for an admin to confirm it ("Under review" on the
     * map; [severityTier] stays at the last confirmed level meanwhile), "confirmed", or null.
     */
    val validation: String? = null,
    val weightedScore: Double,
    val distinctFarms: Int,
    val rawReportCount: Int,
    val isActiveOutbreak: Boolean,
    /** "collecting" (not enough data yet: outbreak status Undetermined), "provisional" or "established". */
    val monitoringStatus: String = "collecting",
    /** Usual farms reporting this disease per week; null until computed. */
    val baselineFarms: Double? = null,
    /** Farms in the 7 days before the current 7 (trend). */
    val lastWeekFarms: Int? = null,
    /** Baseline weeks in which the barangay shared any scan. */
    val dataWeeks: Int = 0,
    /** Verified scans of any kind in those weeks (warm-up progress). */
    val historyScans: Int = 0,
    /** The barangay's first verified scan (warm-up progress). */
    val monitoringSince: Long? = null,
    /** Farms needed this week for Moderate / Severe (null on rows from before baselines). */
    val moderateAt: Int? = null,
    val severeAt: Int? = null,
    /**
     * Map heat on the backend's fixed 0–1 scale (outbreakRules.heatIntensity): Moderate starts at
     * 0.5, Severe at 0.8. Null while collecting data, or from a backend that doesn't send it.
     */
    val intensity: Double? = null
)

/** One verified shared scan with coordinates — one dot on the heatmap. */
data class MapReport(
    val recordId: String,
    val diseaseCode: String,
    val confidence: Double,
    val capturedAt: Long,
    val latitude: Double,
    val longitude: Double,
    val barangay: String,
    val municipality: String,
    /** "active" (last 14 days, counted in the level) or "recent" (14-28 days, drawn faded). */
    val stage: String = "active",
    /** Reporter's profile name, shown in the dot's popup; null if they have none. */
    val reporterName: String? = null,
    /** True for the viewer's own report ("Reported by you"). */
    val mine: Boolean = false
    // Sharing a report is the farmer's consent to show it at its exact location with their name
    // (backend/convex/lib/mapPrivacy.ts); the result sheet says so before they share. Email and
    // phone are never sent.
)

/**
 * Another farmer's walked farm on the Outbreak Map (users.communityFarms): outline + pin with the
 * owner's profile name only. Walked farms are public on the map (backend/convex/lib/mapPrivacy.ts).
 */
data class CommunityFarm(
    val farmId: String,
    val name: String,
    /** Owner's profile name; null if they have none. */
    val ownerName: String?,
    val barangay: String,
    val municipality: String,
    val latitude: Double?,
    val longitude: Double?,
    /** The walked edge as (lat, lng) pairs, at least 3. */
    val boundary: List<Pair<Double, Double>>
)

/**
 * One area's worth of aggregated occurrence counts. Mirrors
 * firebase/gis/gis-service-interface.md's getHeatmapAggregates return shape.
 */
data class HeatmapAggregate(
    val areaLabel: String,
    val count: Int,
    val diseaseBreakdown: Map<String, Int>
)
