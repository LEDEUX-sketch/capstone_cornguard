package com.cornguard.app.ui.scan

import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The fixed "put one leaf in the box" square of the in-app scan camera.
 *
 * It is defined relative to the *visible* camera area (what the preview shows), as a horizontally
 * centred square whose side is [CaptureConfig.boxFraction] of the visible area's short edge and whose
 * centre sits at [CaptureConfig.boxCenterY] of the height (a little above the middle, so the hint and
 * the shutter fit around it). The overlay, the live
 * analysis frames and the captured photo all describe that same visible area (CameraX ViewPort), so
 * the same rule gives the same box in each, whatever their pixel size.
 *
 * Plain Kotlin, so it is unit-tested on the JVM.
 */
object LeafBox {

    /** Integer pixel rectangle; right/bottom exclusive. */
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    /** The box inside an upright image of [width] × [height] pixels. */
    fun boxIn(width: Int, height: Int, fraction: Float, centerY: Float = 0.5f): Box {
        require(width > 0 && height > 0) { "image has no pixels" }
        require(fraction > 0f && fraction <= 1f) { "box fraction must be in (0, 1]" }
        require(centerY in 0f..1f) { "box centre must be in [0, 1]" }
        val side = (min(width, height) * fraction).roundToInt().coerceIn(1, min(width, height))
        val left = (width - side) / 2
        val top = (height * centerY - side / 2f).roundToInt().coerceIn(0, height - side)
        return Box(left, top, left + side, top + side)
    }

    /** Same box in floating-point view coordinates, for drawing. */
    fun boxInView(width: Float, height: Float, fraction: Float, centerY: Float = 0.5f): FloatArray {
        val side = min(width, height) * fraction
        val left = (width - side) / 2f
        val top = (height * centerY - side / 2f).coerceIn(0f, height - side)
        return floatArrayOf(left, top, left + side, top + side)
    }
}
