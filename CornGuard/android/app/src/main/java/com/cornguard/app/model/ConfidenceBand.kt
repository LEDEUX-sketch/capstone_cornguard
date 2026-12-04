package com.cornguard.app.model

/**
 * Plain-language confidence for the result screen ("87% sure · High confidence"). Display only:
 * it never changes the detected class.
 *
 * Two cut-offs with different jobs (SCAN_REVIEW_THRESHOLD.md):
 * - [RETAKE_BELOW] (60%): [LOW] — the result sheet says it isn't sure and offers a retake.
 * - [AUTO_VERIFY_AT] (80%): a shared scan below it waits for an admin before it counts on the map,
 *   so [MEDIUM] and [LOW] both say so. KEEP IN SYNC with AUTO_VERIFY_CONFIDENCE in
 *   backend/convex/lib/scanReview.ts (development value pending decision gate D-07).
 */
enum class ConfidenceBand {
    HIGH, MEDIUM, LOW;

    companion object {
        const val AUTO_VERIFY_AT = 0.80f
        const val HIGH_AT = AUTO_VERIFY_AT
        const val RETAKE_BELOW = 0.60f

        /** [confidence] is 0.0–1.0 (claude/08 Conventions). */
        fun of(confidence: Float): ConfidenceBand = when {
            confidence >= HIGH_AT -> HIGH
            confidence >= RETAKE_BELOW -> MEDIUM
            else -> LOW
        }
    }
}
