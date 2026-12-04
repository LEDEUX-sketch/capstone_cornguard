package com.cornguard.app.location

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** One GPS point of a walked farm boundary. */
data class GeoPoint(val lat: Double, val lng: Double)

/**
 * Plain-Kotlin geometry for farm boundaries walked with GPS (FarmBoundaryFragment). Farms are small
 * (well under a few km across), so each calculation projects the points onto a flat plane in metres
 * around their own middle (equirectangular). The error from that is far below phone GPS error.
 */
object FarmGeometry {

    private const val EARTH_RADIUS_M = 6_371_008.8

    /** Most points kept per boundary; KEEP IN SYNC with backend/convex/users.ts MAX_BOUNDARY_POINTS. */
    const val MAX_POINTS = 1000

    /** Smallest farm that can be saved (about 10 m × 10 m): anything smaller is GPS noise. */
    const val MIN_AREA_SQM = 100.0

    /** Largest farm that can be saved (500 ha); KEEP IN SYNC with backend MAX_FARM_AREA_SQM. */
    const val MAX_AREA_SQM = 5_000_000.0

    /** Great-circle distance in metres. */
    fun distanceM(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt(1 - h))
    }

    /** Average of the points: the farm's map pin and the point its barangay is worked out from. */
    fun centroid(points: List<GeoPoint>): GeoPoint {
        require(points.isNotEmpty()) { "No points" }
        return GeoPoint(points.sumOf { it.lat } / points.size, points.sumOf { it.lng } / points.size)
    }

    /** Area enclosed by the boundary (closed automatically from the last point to the first), m². */
    fun areaSqM(boundary: List<GeoPoint>): Double {
        if (boundary.size < 3) return 0.0
        val xy = project(boundary, centroid(boundary))
        var twice = 0.0
        for (i in xy.indices) {
            val (x1, y1) = xy[i]
            val (x2, y2) = xy[(i + 1) % xy.size]
            twice += x1 * y2 - x2 * y1
        }
        return abs(twice) / 2
    }

    /** Length of the closed boundary, metres. */
    fun perimeterM(boundary: List<GeoPoint>): Double {
        if (boundary.size < 2) return 0.0
        return boundary.indices.sumOf { distanceM(boundary[it], boundary[(it + 1) % boundary.size]) }
    }

    /**
     * How far [point] is from the farm: 0 inside the boundary, otherwise the distance to its nearest
     * edge in metres.
     */
    fun distanceToBoundaryM(point: GeoPoint, boundary: List<GeoPoint>): Double {
        if (boundary.isEmpty()) return Double.POSITIVE_INFINITY
        if (boundary.size < 3) return boundary.minOf { distanceM(point, it) }
        val origin = centroid(boundary)
        val ring = project(boundary, origin)
        val (px, py) = project(listOf(point), origin).first()
        if (contains(ring, px, py)) return 0.0
        return ring.indices.minOf { i ->
            val (ax, ay) = ring[i]
            val (bx, by) = ring[(i + 1) % ring.size]
            segmentDistance(px, py, ax, ay, bx, by)
        }
    }

    /**
     * Thins a long walk to at most [maxPoints] by keeping every n-th point (and always the last),
     * so a big farm stays within the backend's limit without losing its shape.
     */
    fun thin(points: List<GeoPoint>, maxPoints: Int = MAX_POINTS): List<GeoPoint> {
        if (points.size <= maxPoints) return points
        val step = (points.size + maxPoints - 2) / (maxPoints - 1)
        val kept = points.filterIndexed { i, _ -> i % step == 0 }.toMutableList()
        if (kept.last() != points.last()) kept += points.last()
        return kept.take(maxPoints)
    }

    private fun project(points: List<GeoPoint>, origin: GeoPoint): List<Pair<Double, Double>> {
        val cosLat = cos(origin.lat * PI / 180)
        val k = EARTH_RADIUS_M * PI / 180
        return points.map { (it.lng - origin.lng) * k * cosLat to (it.lat - origin.lat) * k }
    }

    /** Even-odd ray cast. */
    private fun contains(ring: List<Pair<Double, Double>>, x: Double, y: Double): Boolean {
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val (xi, yi) = ring[i]
            val (xj, yj) = ring[j]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    private fun segmentDistance(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val lengthSq = dx * dx + dy * dy
        val t = if (lengthSq == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / lengthSq).coerceIn(0.0, 1.0)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }
}
