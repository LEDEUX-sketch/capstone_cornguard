package com.cornguard.app.ui.scan

import kotlin.math.abs

/**
 * Development-only capture values, read from `assets/capture_config.json` (CaptureConfigLoader).
 * No defaults here on purpose: thresholds are not invented in code (claude/15_CLAUDE.md); they
 * stay in the asset until validated values are recorded in claude/09_ML_MODEL_CONTRACT.md.
 *
 * @property analysesPerSecond how often the live check runs on the preview.
 * @property boxFraction side of the leaf box as a fraction of the visible area's short edge.
 * @property boxCenterY vertical position of the box centre, as a fraction of the visible height.
 * @property grid cells per side of the quality grid drawn in the box.
 * @property sampleSize the box is scaled to this many pixels per side before the quality checks.
 * @property minSharpness whole box: variance of the Laplacian (0–255 grey) below this = blurry.
 * @property maxMotion mean absolute grey difference from the previous check above this = moving.
 * @property minBrightness / maxBrightness whole box mean grey outside this range = too dark / bright.
 * @property cellDarkBelow a grid cell whose mean grey is below this is shaded as dark.
 * @property glarePixelLevel a grey value at or above this counts as a blown-out (glare) pixel.
 * @property maxGlareFraction whole box: more glare pixels than this fraction = glare.
 * @property cellGlareFraction a grid cell with more glare pixels than this fraction is shaded.
 * @property requireCornToCapture the photo needs the corn check to pass (false = only advise).
 * @property autoCaptureReadyChecks the photo is taken by itself after this many live checks in a
 *   row are ready ([AutoCapture]); at [analysesPerSecond] = 3, 3 checks ≈ one second held steady.
 */
data class CaptureConfig(
    val analysesPerSecond: Int,
    val boxFraction: Float,
    val boxCenterY: Float,
    val grid: Int,
    val sampleSize: Int,
    val minSharpness: Double,
    val maxMotion: Double,
    val minBrightness: Double,
    val maxBrightness: Double,
    val cellDarkBelow: Double,
    val glarePixelLevel: Int,
    val maxGlareFraction: Double,
    val cellGlareFraction: Double,
    val requireCornToCapture: Boolean,
    val autoCaptureReadyChecks: Int,
) {
    init {
        require(analysesPerSecond in 1..10) { "analyses_per_second must be 1–10" }
        require(boxFraction > 0f && boxFraction <= 1f) { "box_fraction must be in (0, 1]" }
        require(boxCenterY in 0f..1f) { "box_center_y must be in [0, 1]" }
        require(grid in 1..8) { "grid must be 1–8" }
        require(sampleSize >= grid * 4) { "sample_size too small for the grid" }
        require(autoCaptureReadyChecks in 1..30) { "auto_capture_ready_checks must be 1–30" }
    }
}

/** What a grid cell is shaded for. Only problems are drawn; [OK] cells stay clear. */
enum class CellFlag { OK, BLURRY, DARK, GLARE }

/** The one plain instruction shown above the box, most important first. */
enum class CaptureHint { NOT_CORN, TOO_DARK, GLARE, HOLD_STILL, READY }

/** Quality of one live frame's box. [cells] is row-major, [CaptureConfig.grid] squared long. */
data class QualityReport(
    val sharpness: Double,
    val brightness: Double,
    val glareFraction: Double,
    /** Mean grey difference from the previous frame; null for the first frame. */
    val motion: Double?,
    val cells: List<CellFlag>,
    val tooDark: Boolean,
    val glare: Boolean,
    val blurryOrMoving: Boolean,
) {
    val passes: Boolean get() = !tooDark && !glare && !blurryOrMoving
}

/**
 * Photo-quality checks for the leaf box: sharpness (variance of the Laplacian), brightness and
 * glare, overall and per grid cell, plus movement between checks. These describe the *photo*, not
 * the disease: the grid shows where the picture is unclear, never where the model "looked".
 *
 * Input is the box already scaled to [CaptureConfig.sampleSize] squared, as ARGB ints. Plain
 * Kotlin, unit-tested on the JVM.
 */
class LeafQuality(private val config: CaptureConfig) {

    private var previousGrey: DoubleArray? = null

    /** Forget the previous frame (camera reopened or paused), so movement isn't measured across it. */
    fun reset() {
        previousGrey = null
    }

    fun analyse(argb: IntArray, size: Int): QualityReport {
        require(size == config.sampleSize && argb.size == size * size) { "expected ${config.sampleSize}² pixels" }
        val grey = DoubleArray(argb.size) { i ->
            val p = argb[i]
            0.299 * ((p shr 16) and 0xFF) + 0.587 * ((p shr 8) and 0xFF) + 0.114 * (p and 0xFF)
        }
        val laplacian = laplacian(grey, size)

        val brightness = grey.average()
        val glareFraction = grey.count { it >= config.glarePixelLevel } / grey.size.toDouble()
        val sharpness = variance(laplacian)
        val motion = previousGrey?.let { prev -> grey.indices.sumOf { abs(grey[it] - prev[it]) } / grey.size }
        previousGrey = grey

        val tooDark = brightness < config.minBrightness
        val glare = glareFraction > config.maxGlareFraction || brightness > config.maxBrightness
        val blurryOrMoving = sharpness < config.minSharpness || (motion != null && motion > config.maxMotion)

        val cells = cellFlags(grey, laplacian, size, blurryOrMoving, glare)
        return QualityReport(sharpness, brightness, glareFraction, motion, cells, tooDark, glare, blurryOrMoving)
    }

    /**
     * Dark cells and cells mostly blown out ([CaptureConfig.cellGlareFraction]) are always shaded.
     * When the whole box fails on glare, every cell carrying more than [CaptureConfig.maxGlareFraction]
     * glare (or brighter than [CaptureConfig.maxBrightness]) is shaded too, so glare spread thinly
     * over the box never blocks the shutter with nothing marked. Blurry cells are shaded only when
     * the whole box fails the sharpness/movement check: a healthy leaf has smooth patches that would
     * otherwise look "blurry" on a sharp photo.
     */
    private fun cellFlags(
        grey: DoubleArray, laplacian: DoubleArray, size: Int, wholeBlurry: Boolean, wholeGlare: Boolean,
    ): List<CellFlag> {
        val n = config.grid
        val cellSize = size / n
        val cellSharpness = DoubleArray(n * n)
        val flags = MutableList(n * n) { CellFlag.OK }
        for (row in 0 until n) for (col in 0 until n) {
            val values = ArrayList<Double>(cellSize * cellSize)
            val lap = ArrayList<Double>(cellSize * cellSize)
            for (y in row * cellSize until (row + 1) * cellSize) for (x in col * cellSize until (col + 1) * cellSize) {
                values += grey[y * size + x]
                lap += laplacian[y * size + x]
            }
            val i = row * n + col
            cellSharpness[i] = variance(lap.toDoubleArray())
            val glareShare = values.count { it >= config.glarePixelLevel } / values.size.toDouble()
            val mean = values.average()
            flags[i] = when {
                glareShare > config.cellGlareFraction -> CellFlag.GLARE
                wholeGlare && (glareShare > config.maxGlareFraction || mean > config.maxBrightness) -> CellFlag.GLARE
                mean < config.cellDarkBelow -> CellFlag.DARK
                else -> CellFlag.OK
            }
        }
        if (wholeBlurry) {
            for (i in flags.indices) {
                if (flags[i] == CellFlag.OK && cellSharpness[i] < config.minSharpness) flags[i] = CellFlag.BLURRY
            }
        }
        return flags
    }

    companion object {
        /** 4-neighbour Laplacian; border pixels are 0. */
        internal fun laplacian(grey: DoubleArray, size: Int): DoubleArray {
            val out = DoubleArray(grey.size)
            for (y in 1 until size - 1) for (x in 1 until size - 1) {
                val i = y * size + x
                out[i] = grey[i - 1] + grey[i + 1] + grey[i - size] + grey[i + size] - 4 * grey[i]
            }
            return out
        }

        internal fun variance(values: DoubleArray): Double {
            if (values.isEmpty()) return 0.0
            val mean = values.average()
            return values.sumOf { (it - mean) * (it - mean) } / values.size
        }
    }
}

/**
 * Whether a photo may be taken, and the one hint to show. Corn first (a sharp photo of the
 * wrong thing is useless), then light, then steadiness.
 *
 * @param cornProbability the corn gate's score for the box; null = no gate bundled (checks skipped).
 * @param cornThreshold the gate's own decision threshold (corn_gate_config.json).
 */
object CaptureDecision {

    data class Decision(val hint: CaptureHint, val canCapture: Boolean, val cornDetected: Boolean)

    fun decide(quality: QualityReport, cornProbability: Float?, cornThreshold: Float, config: CaptureConfig): Decision {
        val cornDetected = cornProbability == null || cornProbability >= cornThreshold
        val hint = when {
            !cornDetected -> CaptureHint.NOT_CORN
            quality.tooDark -> CaptureHint.TOO_DARK
            quality.glare -> CaptureHint.GLARE
            quality.blurryOrMoving -> CaptureHint.HOLD_STILL
            else -> CaptureHint.READY
        }
        val cornOk = cornDetected || !config.requireCornToCapture
        return Decision(hint, canCapture = cornOk && quality.passes, cornDetected = cornDetected)
    }
}

/**
 * Takes the photo without a button: once the leaf box is ready (corn leaf detected and the photo
 * checks pass) on [CaptureConfig.autoCaptureReadyChecks] live checks in a row, [onCheck] returns
 * true exactly once. Any check that isn't ready starts the count again, so one lucky frame while
 * the phone is still moving doesn't fire it. "Not sure this is corn" never fires it, even when
 * [CaptureConfig.requireCornToCapture] is off: an automatic photo should only be of a corn leaf.
 * Call [reset] whenever the camera opens again or a photo attempt fails.
 */
class AutoCapture(private val readyChecksNeeded: Int) {
    private var readyInARow = 0
    private var fired = false

    /** How many ready checks in a row so far (for the on-screen countdown). */
    val progress: Int get() = readyInARow

    /** Feeds one live check; true = take the photo now. */
    fun onCheck(decision: CaptureDecision.Decision): Boolean {
        if (fired) return false
        val ready = decision.canCapture && decision.hint == CaptureHint.READY
        readyInARow = if (ready) readyInARow + 1 else 0
        if (readyInARow >= readyChecksNeeded) {
            fired = true
            return true
        }
        return false
    }

    fun reset() {
        readyInARow = 0
        fired = false
    }
}
