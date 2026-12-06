package com.cornguard.app.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FarmGeometryTest {

    // ~100 m × ~100 m square near Valencia City, Bukidnon (1° lat ≈ 111,195 m).
    private val lat0 = 7.9
    private val lng0 = 125.1
    private val dLat = 100.0 / 111_195.0
    private val dLng = 100.0 / (111_195.0 * Math.cos(Math.toRadians(lat0)))
    private val square = listOf(
        GeoPoint(lat0, lng0),
        GeoPoint(lat0, lng0 + dLng),
        GeoPoint(lat0 + dLat, lng0 + dLng),
        GeoPoint(lat0 + dLat, lng0),
    )

    @Test
    fun `area of a 100 m square is about one hectare`() {
        assertEquals(10_000.0, FarmGeometry.areaSqM(square), 50.0)
    }

    @Test
    fun `area does not depend on walking direction`() {
        assertEquals(FarmGeometry.areaSqM(square), FarmGeometry.areaSqM(square.reversed()), 0.001)
    }

    @Test
    fun `perimeter of a 100 m square is about 400 m`() {
        assertEquals(400.0, FarmGeometry.perimeterM(square), 2.0)
    }

    @Test
    fun `a point inside the farm is 0 m away`() {
        val middle = GeoPoint(lat0 + dLat / 2, lng0 + dLng / 2)
        assertEquals(0.0, FarmGeometry.distanceToBoundaryM(middle, square), 0.0)
    }

    @Test
    fun `a point 50 m east of the farm is about 50 m away`() {
        val east = GeoPoint(lat0 + dLat / 2, lng0 + dLng * 1.5)
        assertEquals(50.0, FarmGeometry.distanceToBoundaryM(east, square), 1.0)
    }

    @Test
    fun `a point beyond a corner is measured to the corner`() {
        // 30 m north and 40 m east of the north-east corner: 50 m diagonally.
        val p = GeoPoint(lat0 + dLat * 1.3, lng0 + dLng * 1.4)
        assertEquals(50.0, FarmGeometry.distanceToBoundaryM(p, square), 1.0)
    }

    @Test
    fun `thin keeps at most the limit and always the last point`() {
        val walk = (0 until 2_500).map { GeoPoint(lat0 + it * 1e-6, lng0) }
        val thinned = FarmGeometry.thin(walk, 1_000)
        assertTrue(thinned.size <= 1_000)
        assertEquals(walk.first(), thinned.first())
        assertEquals(walk.last(), thinned.last())
    }

    @Test
    fun `thin leaves a short walk alone`() {
        assertEquals(square, FarmGeometry.thin(square))
    }

    private val metreLat = 1.0 / 111_195.0
    private val metreLng = 1.0 / (111_195.0 * Math.cos(Math.toRadians(lat0)))
    private fun at(northM: Double, eastM: Double) = GeoPoint(lat0 + northM * metreLat, lng0 + eastM * metreLng)
    private fun northM(p: GeoPoint) = (p.lat - lat0) / metreLat

    @Test
    fun `smooth pulls a stray fix back toward the line`() {
        // Walking east along y = 0; the middle fix strays 8 m north.
        val walk = (0..8).map { at(if (it == 4) 8.0 else 0.0, it * 4.0) }
        val smoothed = FarmGeometry.smooth(walk, List(walk.size) { 5f }, 10f)
        assertTrue(northM(smoothed[4]) < 4.0)
        assertEquals(walk.first(), smoothed.first())
        assertEquals(walk.last(), smoothed.last())
    }

    @Test
    fun `smooth trusts accurate fixes more than rough ones`() {
        val walk = (0..8).map { at(if (it == 4) 8.0 else 0.0, it * 4.0) }
        val strayIsRough = FarmGeometry.smooth(walk, List(walk.size) { if (it == 4) 10f else 3f }, 10f)
        val strayIsSharp = FarmGeometry.smooth(walk, List(walk.size) { if (it == 4) 3f else 10f }, 10f)
        assertTrue(northM(strayIsRough[4]) < northM(strayIsSharp[4]))
    }

    @Test
    fun `simplify straightens an edge but keeps the corner`() {
        // East 40 m with ±0.5 m wobble, then north 40 m.
        val walk = (0..10).map { at(if (it % 2 == 0) 0.5 else -0.5, it * 4.0) } +
            (1..10).map { at(it * 4.0, 40.0) }
        val simple = FarmGeometry.simplify(walk, 1.5)
        assertTrue(simple.size <= 4)
        assertTrue(simple.any { FarmGeometry.distanceM(it, at(0.5, 40.0)) < 1.0 })
        assertEquals(walk.first(), simple.first())
        assertEquals(walk.last(), simple.last())
    }
}
