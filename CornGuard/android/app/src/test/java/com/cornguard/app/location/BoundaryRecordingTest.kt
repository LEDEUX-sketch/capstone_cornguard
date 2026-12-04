package com.cornguard.app.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundaryRecordingTest {

    private val lat0 = 7.9
    private val lng0 = 125.1
    private val metreLat = 1.0 / 111_195.0
    private val metreLng = 1.0 / (111_195.0 * Math.cos(Math.toRadians(lat0)))

    private fun at(northM: Double, eastM: Double) = GeoPoint(lat0 + northM * metreLat, lng0 + eastM * metreLng)

    /** Walks the edge of a [sizeM] square, one fix every [stepM]. */
    private fun walkSquare(recording: BoundaryRecording, sizeM: Double, stepM: Double = 5.0) {
        val steps = (sizeM / stepM).toInt()
        for (i in 0 until steps) recording.offer(at(0.0, i * stepM), 5f)
        for (i in 0 until steps) recording.offer(at(i * stepM, sizeM), 5f)
        for (i in 0 until steps) recording.offer(at(sizeM, sizeM - i * stepM), 5f)
        for (i in 0 until steps) recording.offer(at(sizeM - i * stepM, 0.0), 5f)
    }

    @Test
    fun `inaccurate fixes are skipped`() {
        val r = BoundaryRecording()
        assertFalse(r.offer(at(0.0, 0.0), 35f))
        assertTrue(r.offer(at(0.0, 0.0), 8f))
        assertEquals(1, r.points.size)
    }

    @Test
    fun `standing still does not add points`() {
        val r = BoundaryRecording()
        r.offer(at(0.0, 0.0), 5f)
        assertFalse(r.offer(at(1.0, 1.0), 5f))
        assertTrue(r.offer(at(4.0, 0.0), 5f))
        assertEquals(2, r.points.size)
    }

    @Test
    fun `a walked 100 m square can be saved and is about a hectare`() {
        val r = BoundaryRecording()
        walkSquare(r, 100.0)
        assertNull(r.problem())
        assertEquals(10_000.0, r.areaSqM(), 300.0)
        assertEquals(400.0, r.walkedM(), 10.0)
        assertTrue(r.gapToStartM() < 10.0)
    }

    @Test
    fun `too few points cannot be saved`() {
        val r = BoundaryRecording()
        r.offer(at(0.0, 0.0), 5f)
        r.offer(at(0.0, 50.0), 5f)
        assertEquals(BoundaryRecording.Problem.TOO_FEW_POINTS, r.problem())
    }

    @Test
    fun `a walk along a straight line is too small to be a farm`() {
        val r = BoundaryRecording()
        for (i in 0..20) r.offer(at(0.0, i * 5.0), 5f)
        assertEquals(BoundaryRecording.Problem.TOO_SMALL, r.problem())
    }

    @Test
    fun `reset clears the walk`() {
        val r = BoundaryRecording()
        walkSquare(r, 50.0)
        r.reset()
        assertTrue(r.points.isEmpty())
    }
}
