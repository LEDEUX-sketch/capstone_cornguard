package com.cornguard.app.ui.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LeafQualityTest {

    private val config = CaptureConfig(
        analysesPerSecond = 3, boxFraction = 0.8f, boxCenterY = 0.5f, grid = 4, sampleSize = 32,
        minSharpness = 20.0, maxMotion = 14.0, minBrightness = 50.0, maxBrightness = 220.0,
        cellDarkBelow = 40.0, glarePixelLevel = 250, maxGlareFraction = 0.08, cellGlareFraction = 0.3,
        requireCornToCapture = true, autoCaptureReadyChecks = 3,
    )
    private val size = config.sampleSize

    private fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    private fun image(pixel: (x: Int, y: Int) -> Int) = IntArray(size * size) { pixel(it % size, it / size) }

    /** Sharp, mid-grey texture: random values around 128. */
    private fun textured(seed: Int = 1): IntArray {
        val rnd = Random(seed)
        return image { _, _ -> grey(70 + rnd.nextInt(120)) }
    }

    @Test
    fun sharpWellLitTexturePasses() {
        val report = LeafQuality(config).analyse(textured(), size)
        assertTrue(report.passes)
        assertNull("no movement on the first frame", report.motion)
        assertTrue(report.cells.all { it == CellFlag.OK })
    }

    @Test
    fun flatImageIsBlurryAndShadesItsCells() {
        val report = LeafQuality(config).analyse(image { _, _ -> grey(128) }, size)
        assertTrue(report.blurryOrMoving)
        assertFalse(report.passes)
        assertTrue(report.cells.all { it == CellFlag.BLURRY })
    }

    @Test
    fun smoothPatchOnASharpPhotoIsNotShadedBlurry() {
        // Left half textured, right half flat (a smooth healthy leaf area): the photo is sharp overall.
        val rnd = Random(2)
        val report = LeafQuality(config).analyse(image { x, _ -> if (x < size / 2) grey(40 + rnd.nextInt(180)) else grey(128) }, size)
        assertFalse(report.blurryOrMoving)
        assertTrue(report.cells.none { it == CellFlag.BLURRY })
    }

    @Test
    fun darkImageIsTooDark() {
        val report = LeafQuality(config).analyse(image { x, y -> grey(((x + y) % 2) * 40) }, size)
        assertTrue(report.tooDark)
        assertTrue(report.cells.all { it == CellFlag.DARK })
    }

    @Test
    fun blownOutCornerIsGlare() {
        val rnd = Random(3)
        // Top-left quarter pure white (glare), the rest textured.
        val report = LeafQuality(config).analyse(
            image { x, y -> if (x < size / 2 && y < size / 2) grey(255) else grey(70 + rnd.nextInt(120)) }, size
        )
        assertTrue(report.glare)
        assertEquals(CellFlag.GLARE, report.cells[0])
        assertEquals(CellFlag.OK, report.cells[15])
    }

    @Test
    fun glareSpreadThinlyStillShadesCells() {
        // Every 5th pixel blown out (20 %): fails the whole box (8 %) though no cell reaches 30 %.
        val rnd = Random(8)
        val report = LeafQuality(config).analyse(
            image { x, y -> if ((x + y * size) % 5 == 0) grey(255) else grey(70 + rnd.nextInt(120)) }, size
        )
        assertTrue(report.glare)
        assertFalse(report.passes)
        assertTrue("failing on glare must show where", report.cells.any { it == CellFlag.GLARE })
    }

    @Test
    fun movementBetweenChecksFailsAndResetForgetsIt() {
        val quality = LeafQuality(config)
        quality.analyse(textured(seed = 4), size)
        val moved = quality.analyse(textured(seed = 5), size)
        assertTrue(moved.motion!! > config.maxMotion)
        assertTrue(moved.blurryOrMoving)

        val same = textured(seed = 6)
        quality.analyse(same, size)
        assertEquals(0.0, quality.analyse(same, size).motion!!, 1e-9)

        quality.reset()
        assertNull(quality.analyse(textured(seed = 7), size).motion)
    }

    @Test
    fun hintOrderIsCornThenLightThenSteadiness() {
        val q = LeafQuality(config)
        val dark = q.analyse(IntArray(size * size) { grey(10) }, size)
        assertEquals(CaptureHint.NOT_CORN, CaptureDecision.decide(dark, 0.2f, 0.5f, config).hint)
        assertEquals(CaptureHint.TOO_DARK, CaptureDecision.decide(dark, 0.9f, 0.5f, config).hint)

        val good = LeafQuality(config).analyse(textured(), size)
        val ready = CaptureDecision.decide(good, 0.9f, 0.5f, config)
        assertEquals(CaptureHint.READY, ready.hint)
        assertTrue(ready.canCapture && ready.cornDetected)
    }

    @Test
    fun cornRequirementCanBeRelaxedForDemos() {
        val good = LeafQuality(config).analyse(textured(), size)
        assertFalse(CaptureDecision.decide(good, 0.3f, 0.5f, config).canCapture)

        val relaxed = config.copy(requireCornToCapture = false)
        val decision = CaptureDecision.decide(good, 0.3f, 0.5f, relaxed)
        assertTrue(decision.canCapture)
        assertEquals("still tells the farmer", CaptureHint.NOT_CORN, decision.hint)
    }

    @Test
    fun noGateMeansCornCheckIsSkipped() {
        val good = LeafQuality(config).analyse(textured(), size)
        assertTrue(CaptureDecision.decide(good, null, 0.5f, config).canCapture)
    }

    @Test
    fun boxIsACentredSquareOfTheShortEdge() {
        val box = LeafBox.boxIn(1080, 1480, 0.8f)
        assertEquals(864, box.width)
        assertEquals(box.width, box.height)
        assertEquals((1080 - 864) / 2, box.left)
        assertEquals((1480 - 864) / 2, box.top)
        // Same rule in a landscape analysis frame.
        val wide = LeafBox.boxIn(640, 480, 0.8f)
        assertEquals(384, wide.width)
        assertEquals(128, wide.left)
        assertEquals(48, wide.top)
        val view = LeafBox.boxInView(1080f, 1480f, 0.8f)
        assertEquals(box.left.toFloat(), view[0], 0.5f)
        assertEquals(box.top.toFloat(), view[1], 0.5f)
    }

    @Test
    fun boxCanSitAboveTheMiddleAndStaysInside() {
        val box = LeafBox.boxIn(1000, 2000, 0.5f, centerY = 0.4f)
        assertEquals(500, box.width)
        assertEquals(800 - 250, box.top)
        // Same fractions on a smaller copy of the same visible area give the same relative box.
        val small = LeafBox.boxIn(500, 1000, 0.5f, centerY = 0.4f)
        assertEquals(box.top / 2, small.top)
        assertEquals(box.left / 2, small.left)
        // Never leaves the image.
        assertEquals(0, LeafBox.boxIn(1000, 1000, 0.9f, centerY = 0.1f).top)
        val view = LeafBox.boxInView(1000f, 2000f, 0.5f, 0.4f)
        assertEquals(box.top.toFloat(), view[1], 0.5f)
    }
}
