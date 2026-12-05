package com.cornguard.app.ui.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCaptureTest {

    private val ready = CaptureDecision.Decision(CaptureHint.READY, canCapture = true, cornDetected = true)
    private val moving = CaptureDecision.Decision(CaptureHint.HOLD_STILL, canCapture = false, cornDetected = true)
    private val unsure = CaptureDecision.Decision(CaptureHint.NOT_CORN, canCapture = true, cornDetected = false)

    @Test
    fun `fires once after the needed ready checks in a row`() {
        val auto = AutoCapture(3)
        assertFalse(auto.onCheck(ready))
        assertFalse(auto.onCheck(ready))
        assertTrue(auto.onCheck(ready))
        assertFalse(auto.onCheck(ready))
    }

    @Test
    fun `a check that is not ready starts the count again`() {
        val auto = AutoCapture(3)
        auto.onCheck(ready)
        auto.onCheck(ready)
        assertFalse(auto.onCheck(moving))
        assertEquals(0, auto.progress)
        assertFalse(auto.onCheck(ready))
        assertFalse(auto.onCheck(ready))
        assertTrue(auto.onCheck(ready))
    }

    @Test
    fun `not sure it is corn never fires even when capture is allowed`() {
        val auto = AutoCapture(1)
        repeat(10) { assertFalse(auto.onCheck(unsure)) }
    }

    @Test
    fun `reset allows another photo after a failed attempt`() {
        val auto = AutoCapture(1)
        assertTrue(auto.onCheck(ready))
        assertFalse(auto.onCheck(ready))
        auto.reset()
        assertTrue(auto.onCheck(ready))
    }
}
