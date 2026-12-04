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
}
