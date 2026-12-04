package com.cornguard.app.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ConfidenceBandTest {

    @Test
    fun bandsFollowTheThresholds() {
        assertEquals(ConfidenceBand.HIGH, ConfidenceBand.of(0.95f))
        assertEquals(ConfidenceBand.HIGH, ConfidenceBand.of(0.80f))
        assertEquals(ConfidenceBand.MEDIUM, ConfidenceBand.of(0.7999f))
        assertEquals(ConfidenceBand.MEDIUM, ConfidenceBand.of(0.60f))
        assertEquals(ConfidenceBand.LOW, ConfidenceBand.of(0.5999f))
        assertEquals(ConfidenceBand.LOW, ConfidenceBand.of(0f))
    }

    @Test
    fun autoVerifyMatchesTheBackendCutOff() {
        // backend/convex/lib/scanReview.ts AUTO_VERIFY_CONFIDENCE = 0.8
        assertEquals(0.8f, ConfidenceBand.AUTO_VERIFY_AT)
        assertEquals(ConfidenceBand.HIGH, ConfidenceBand.of(ConfidenceBand.AUTO_VERIFY_AT))
    }

    @Test
    fun retakeIsOfferedBelowSixtyPercent() {
        assertEquals(0.6f, ConfidenceBand.RETAKE_BELOW)
    }
}
