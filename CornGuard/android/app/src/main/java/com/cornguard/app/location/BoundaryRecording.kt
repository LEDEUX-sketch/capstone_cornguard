package com.cornguard.app.location

/**
 * The points of a farm boundary being walked (FarmBoundaryFragment: Start → walk the edge → Stop).
 * A GPS fix becomes a point only if it is accurate enough ([maxAccuracyM]) and the farmer has moved
 * at least [minStepM] since the last point, so standing still doesn't pile up GPS jitter.
 *
 * [points] are the raw fixes, drawn live while walking. [cleaned] is what gets saved: the same walk
 * smoothed (accuracy-weighted) and simplified, so GPS wobble doesn't zigzag through neighbours' lots.
 */
class BoundaryRecording(
    private val maxAccuracyM: Float = MAX_ACCURACY_M,
    private val minStepM: Double = MIN_STEP_M,
) {
    enum class Problem { TOO_FEW_POINTS, TOO_SMALL, TOO_LARGE }

    private val _points = mutableListOf<GeoPoint>()
    private val _accuracyM = mutableListOf<Float?>()
    val points: List<GeoPoint> get() = _points.toList()

    /** Adds the fix if it passes the filters; returns whether it was kept. Null accuracy = unknown, kept. */
    fun offer(point: GeoPoint, accuracyM: Float?): Boolean {
        if (accuracyM != null && accuracyM > maxAccuracyM) return false
        val last = _points.lastOrNull()
        if (last != null && FarmGeometry.distanceM(last, point) < minStepM) return false
        _points += point
        _accuracyM += accuracyM
        return true
    }

    fun reset() {
        _points.clear()
        _accuracyM.clear()
    }

    /** The walk as it will be saved: smoothed, then straight runs reduced to their ends. */
    fun cleaned(): List<GeoPoint> {
        if (_points.size < 3) return points
        val smoothed = FarmGeometry.smooth(_points, _accuracyM, unknownAccuracyM = maxAccuracyM)
        val simplified = FarmGeometry.simplify(smoothed, SIMPLIFY_TOLERANCE_M)
        // A walk that simplifies to a line is still judged on its raw points (TOO_SMALL, not TOO_FEW).
        return if (simplified.size >= 3) simplified else smoothed
    }

    /** Distance walked so far along the raw points (not closed). */
    fun walkedM(): Double = _points.zipWithNext { a, b -> FarmGeometry.distanceM(a, b) }.sum()

    /** Area of the raw walk so far (live readout while walking). */
    fun areaSqM(): Double = FarmGeometry.areaSqM(_points)

    /** How far the last point is from the first: the straight line that will close the boundary. */
    fun gapToStartM(): Double =
        if (_points.size < 2) 0.0 else FarmGeometry.distanceM(_points.last(), _points.first())

    /** Why the walked boundary can't be saved as a farm, or null if it can. Judged on [cleaned]. */
    fun problem(): Problem? {
        if (_points.size < 3) return Problem.TOO_FEW_POINTS
        val area = FarmGeometry.areaSqM(cleaned())
        return when {
            area < FarmGeometry.MIN_AREA_SQM -> Problem.TOO_SMALL
            area > FarmGeometry.MAX_AREA_SQM -> Problem.TOO_LARGE
            else -> null
        }
    }

    companion object {
        /**
         * Fixes less accurate than this (metres, 68%) are skipped. Was 20 m; walks between houses
         * (field test 2026-12-05) drifted 5–10 m into neighbouring lots, so only good fixes are kept.
         */
        const val MAX_ACCURACY_M = 10f
        const val MIN_STEP_M = 3.0

        /** Points closer than this to the line between their neighbours are dropped as wobble. */
        const val SIMPLIFY_TOLERANCE_M = 1.5
    }
}
