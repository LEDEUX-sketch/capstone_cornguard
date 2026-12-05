package com.cornguard.app.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Runs against the real bundled list (assets/geo/ph-places.txt). */
class PhPlacesTest {

    private val places = PhPlaces(File("src/main/assets/${PhPlaces.ASSET_PATH}").readText())
    private val resolver = BarangayResolver(File("src/main/assets/${BarangayResolver.ASSET_PATH}").readText())

    @Test
    fun coversTheWholeCountry() {
        assertTrue("only ${places.size} barangays", places.size > 41_000)
    }

    @Test
    fun bukidnonUsesTheOutbreakMapsExactNames() {
        resolver.barangays.forEach { b ->
            val found = places.find(b.name, b.municipality, BarangayResolver.PROVINCE)
            assertEquals("${b.name}, ${b.municipality}", PhPlaces.Place(b.name, b.municipality, "Bukidnon"), found)
        }
    }

    @Test
    fun typingSuggestsTheBarangayWithItsTownAndProvince() {
        val top = places.searchBarangays("camaman").first()
        assertEquals("Camaman-an", top.barangay)
        assertEquals("Misamis Oriental", top.province)
        assertTrue(top.municipality.contains("Cagayan", ignoreCase = true))
    }

    @Test
    fun theTownAlreadyTypedRanksItsBarangaysFirst() {
        val top = places.searchBarangays("san", inTown = "Manolo Fortich").first()
        assertEquals(PhPlaces.Place("San Miguel", "Manolo Fortich", "Bukidnon"), top)
        // "(Pob.)" barangays can still be found by typing it.
        assertTrue(places.searchBarangays("lahug pob").any { it.barangay == "Lahug (Pob.)" })
    }

    @Test
    fun townsAndProvincesAreSuggestedToo() {
        assertEquals("Cebu", places.searchTowns("carcar").first().province)
        assertEquals("Bukidnon", places.searchProvinces("bukid").first().province)
    }

    @Test
    fun findForgivesCaseAccentsAndCityOf() {
        val lasPinas = places.find("almanza uno", "las pinas", "metro manila")
        assertNotNull(lasPinas)
        assertEquals("City of Las Piñas", lasPinas!!.municipality)
        assertNull(places.find("Camaman-an", "Manolo Fortich", "Bukidnon"))
        assertNull(places.find("Nowhere", "Cebu City", "Cebu"))
    }

    @Test
    fun onlineNamesSnapToTheListsSpelling() {
        // Nominatim gives the region for a city with no province, and drops "(Pob.)".
        val lahug = places.match(Area("Lahug", "Cebu City", "Central Visayas"))
        assertEquals(PhPlaces.Place("Lahug (Pob.)", "City of Cebu", "Cebu"), lahug)
        assertNull(places.match(Area("Fatima", "Cebu City", "Central Visayas")))
    }
}
