package com.cornguard.app.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceLookupTest {

    @Test
    fun cebuCityBarangayParsesToAllThreeFields() {
        val body = """
            {"place_id":1,"lat":"10.33","lon":"123.89","display_name":"Lahug, Cebu City, Central Visayas",
             "address":{"quarter":"Lahug","city":"Cebu City","province":"Cebu","region":"Central Visayas",
                        "postcode":"6000","country":"Philippines","country_code":"ph"}}
        """.trimIndent()
        val area = PlaceLookup.parseNominatim(body)
        assertEquals(Area("Lahug", "Cebu City", "Cebu"), area)
        assertTrue(area!!.isComplete)
    }

    @Test
    fun villageAndTownWinOverWiderNames() {
        val body = """
            {"address":{"village":"Poblacion","suburb":"District 1","town":"Kalamansig",
                        "municipality":"Ignored","state":"Sultan Kudarat","region":"Soccsksargen"}}
        """.trimIndent()
        assertEquals(Area("Poblacion", "Kalamansig", "Sultan Kudarat"), PlaceLookup.parseNominatim(body))
    }

    @Test
    fun missingPartsAreBlankNotNull() {
        val area = PlaceLookup.parseNominatim("""{"address":{"city":"Davao City","region":"Davao Region"}}""")
        assertEquals(Area("", "Davao City", "Davao Region"), area)
        assertFalse(area!!.isComplete)
    }

    @Test
    fun errorsAndEmptyAddressesGiveNull() {
        assertNull(PlaceLookup.parseNominatim("""{"error":"Unable to geocode"}"""))
        assertNull(PlaceLookup.parseNominatim("""{"address":{"country":"Philippines"}}"""))
        assertNull(PlaceLookup.parseNominatim("not json"))
    }
}
