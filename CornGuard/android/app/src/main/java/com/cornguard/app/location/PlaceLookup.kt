package com.cornguard.app.location

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** A place's barangay / municipality / province, as shown in the profile and on a farm. */
data class Area(val barangay: String, val municipality: String, val province: String) {
    val isComplete: Boolean get() = barangay.isNotBlank() && municipality.isNotBlank() && province.isNotBlank()
}

/**
 * Online place names for a point outside Bukidnon (inside it, [BarangayResolver] answers offline).
 * Uses OpenStreetMap Nominatim reverse geocoding; any failure (offline, timeout, odd reply) gives
 * null, and the farmer types the names instead.
 */
class PlaceLookup(private val endpoint: String = "https://nominatim.openstreetmap.org/reverse") {

    suspend fun reverse(latitude: Double, longitude: Double): Area? = withContext(Dispatchers.IO) {
        runCatching {
            val url = URL(
                String.format(
                    Locale.US, "%s?format=jsonv2&lat=%.6f&lon=%.6f&zoom=18&addressdetails=1&accept-language=en",
                    endpoint, latitude, longitude,
                )
            )
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            try {
                if (conn.responseCode != 200) return@runCatching null
                parseNominatim(conn.inputStream.bufferedReader().use { it.readText() })
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    companion object {
        private const val TIMEOUT_MS = 10_000
        private const val USER_AGENT = "CornGuard-Android"

        private val BARANGAY_KEYS = listOf("village", "quarter", "suburb", "neighbourhood", "hamlet", "residential")
        private val MUNICIPALITY_KEYS = listOf("city", "town", "municipality", "city_district")
        private val PROVINCE_KEYS = listOf("province", "state", "region")

        private val json = Json { ignoreUnknownKeys = true }

        /** Nominatim reverse reply → [Area]; blank fields where OSM has nothing. Null if no address at all. */
        fun parseNominatim(body: String): Area? {
            val address = runCatching { json.parseToJsonElement(body).jsonObject["address"]?.jsonObject }
                .getOrNull() ?: return null
            val area = Area(
                barangay = address.first(BARANGAY_KEYS),
                municipality = address.first(MUNICIPALITY_KEYS),
                province = address.first(PROVINCE_KEYS),
            )
            return if (area.barangay.isBlank() && area.municipality.isBlank() && area.province.isBlank()) null else area
        }

        private fun JsonObject.first(keys: List<String>): String = keys.firstNotNullOfOrNull { key ->
            runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        } ?: ""
    }
}
