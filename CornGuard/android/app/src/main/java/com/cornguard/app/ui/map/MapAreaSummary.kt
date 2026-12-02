package com.cornguard.app.ui.map

import com.cornguard.app.data.model.BarangayStat

/**
 * What the outbreak map's bottom sheet says about one barangay: its level this week for the
 * selected disease filter, and which stat row the explanation sentence is about. Pure (no Android
 * types) so it is unit-tested (MapAreaSummaryTest). The level comes from the backend's severity
 * tier, which is capped at what CornGuard admins have confirmed; a rise still waiting for an admin
 * (validation "pending") reads as REVIEW ("Under review") instead of Moderate/Severe. Intensity only
 * orders rows of the same tier.
 */
object MapAreaSummary {

    enum class Level { NONE, COLLECTING, MILD, REVIEW, MODERATE, SEVERE }

    data class Summary(
        val level: Level,
        /** The row the explanation is about (hottest one); null when there are no reports. */
        val lead: BarangayStat?,
        /** Other diseases reported here (same filter), hottest first. */
        val others: List<BarangayStat>
    )

    /** Warm-up before detection starts. KEEP IN SYNC with OUTBREAK_RULES in backend/convex/lib/outbreakRules.ts. */
    const val WARMUP_WEEKS = 4
    const val WARMUP_SCANS = 10
    private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

    /**
     * @param diseaseFilter null = all diseases, otherwise one disease code (the sheet's pills).
     */
    fun summarize(
        stats: List<BarangayStat>,
        barangay: String,
        municipality: String,
        diseaseFilter: String?
    ): Summary {
        val here = stats.filter {
            it.barangay == barangay && it.municipality == municipality &&
                (diseaseFilter == null || it.diseaseCode == diseaseFilter) &&
                it.distinctFarms > 0
        }
        val (collecting, monitored) = here.partition { it.monitoringStatus == "collecting" }
        val ordered = monitored.sortedWith(
            compareByDescending<BarangayStat> { rank(it) }
                .thenByDescending { it.intensity ?: -1.0 }
                .thenByDescending { it.distinctFarms }
        ) + collecting.sortedByDescending { it.distinctFarms }
        val lead = ordered.firstOrNull() ?: return Summary(Level.NONE, null, emptyList())
        val level = if (lead.monitoringStatus == "collecting") Level.COLLECTING else levelOf(lead)
        return Summary(level, lead, ordered.drop(1))
    }

    /** Whole weeks of data collected so far, capped at the warm-up length. */
    fun warmupWeeks(stat: BarangayStat, now: Long): Int {
        val since = stat.monitoringSince ?: return 0
        return ((now - since) / WEEK_MS).toInt().coerceIn(0, WARMUP_WEEKS)
    }

    /**
     * A monitored row's level. A confirmed Moderate/Severe shows as such even while a further rise
     * waits for review; only a row still at Mild with a pending rise reads "Under review".
     */
    fun levelOf(stat: BarangayStat): Level = when {
        stat.severityTier == "severe" -> Level.SEVERE
        stat.severityTier == "moderate" -> Level.MODERATE
        stat.validation == "pending" -> Level.REVIEW
        else -> Level.MILD
    }

    private fun rank(stat: BarangayStat) = when (levelOf(stat)) {
        Level.SEVERE -> 3
        Level.MODERATE -> 2
        Level.REVIEW -> 1
        else -> 0
    }
}
