package com.cornguard.app.location

/**
 * The points of a farm boundary being walked (FarmBoundaryFragment: Start → walk the edge → Stop).
 * A GPS fix becomes a point only if it is accurate enough ([maxAccuracyM]) and the farmer has moved
 * at least [minStepM] since the last point, so standing still doesn't pile up GPS jitter.
 */
class BoundaryRecording(
    private val maxAccuracyM: Float = MAX_ACCURACY_M,
    private val minStepM: Double = MIN_STEP_M,
) {
    enum class Problem { TOO_FEW_POINTS, TOO_SMALL, TOO_LARGE }

    private val _points = mutableListOf<GeoPoint>()
    val points: List<GeoPoint> get() = _points.toList()

    /** Adds the fix if it passes the filters; returns whether it was kept. Null accuracy = unknown, kept. */
    fun offer(point: GeoPoint, accuracyM: Float?): Boolean {
        if (accuracyM != null && accuracyM > maxAccuracyM) return false
        val last = _points.lastOrNull()
        if (last != null && FarmGeometry.distanceM(last, point) < minStepM) return false
        _points += point
        return true
    }

    fun reset() = _points.clear()

    /** Distance walked so far along the points (not closed). */
    fun walkedM(): Double = _points.zipWithNext { a, b -> FarmGeometry.distanceM(a, b) }.sum()

    fun areaSqM(): Double = FarmGeometry.areaSqM(_points)

    /** How far the last point is from the first: the straight line that will close the boundary. */
    fun gapToStartM(): Double =
        if (_points.size < 2) 0.0 else FarmGeometry.distanceM(_points.last(), _points.first())

    /** Why the walked boundary can't be saved as a farm, or null if it can. */
    fun problem(): Problem? = when {
        _points.size < 3 -> Problem.TOO_FEW_POINTS
        areaSqM() < FarmGeometry.MIN_AREA_SQM -> Problem.TOO_SMALL
        areaSqM() > FarmGeometry.MAX_AREA_SQM -> Problem.TOO_LARGE
        else -> null
    }

    companion object {
        /** Fixes less accurate than this (metres, 68%) are skipped. */
        const val MAX_ACCURACY_M = 20f
        const val MIN_STEP_M = 3.0
    }
}
