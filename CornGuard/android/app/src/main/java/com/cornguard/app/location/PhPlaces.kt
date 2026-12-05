package com.cornguard.app.location

import java.text.Normalizer

/**
 * Every barangay in the Philippines with its municipality/city and province, bundled at
 * `assets/geo/ph-places.txt` (built by gis/ph-places/build_ph_places.py from the PSA's PSGC;
 * Bukidnon's rows use the outbreak map's own boundary names). Powers the type-ahead list on the
 * area fields, so a profile or farm always gets one spelling per place.
 *
 * Pure JVM (no Android types), so it's unit-testable off-device.
 */
class PhPlaces(text: String) {

    /** One barangay; also used for a town ([barangay] empty) or a province (both empty). */
    data class Place(val barangay: String, val municipality: String, val province: String) {
        val area: Area get() = Area(barangay, municipality, province)
    }

    /** [key]/[words]/[full]: search spelling ("(Pob.)" kept); [short]: name without "City of"/"(Pob.)". */
    private class Entry(val place: Place, val key: String, val short: String, val words: List<String>, val full: String) {
        val town = normalize(place.municipality)
        val province = normalize(place.province)
    }

    private val barangays = ArrayList<Entry>(43_000)
    private val towns = ArrayList<Entry>(1_700)
    private val provinceEntries = ArrayList<Entry>(90)

    /** normalised barangay|town|province → place, for [find]. */
    private val byKey = HashMap<String, Place>(64_000)
    /** normalised town|province → towns, for [match]. */
    private val townsByName = HashMap<String, MutableList<Place>>()

    init {
        var province = ""
        var town = ""
        text.lineSequence().forEach { line ->
            when {
                line.isBlank() -> Unit
                line.startsWith("P\t") -> {
                    province = line.substring(2)
                    provinceEntries += entry(Place("", "", province), province, province)
                }
                line.startsWith("M\t") -> {
                    town = line.substring(2)
                    val place = Place("", town, province)
                    towns += entry(place, town, "$town $province")
                    townsByName.getOrPut(normalize(town)) { mutableListOf() } += place
                }
                else -> {
                    val place = Place(line, town, province)
                    barangays += entry(place, line, "$line $town $province")
                    byKey["${normalize(line)}|${normalize(town)}|${normalize(province)}"] = place
                }
            }
        }
    }

    val size: Int get() = barangays.size

    /**
     * Barangays matching [query] (name first, then "barangay town" style), best first. Places in
     * [inTown] / [inProvince] (what the other fields already hold) and in Bukidnon rank higher.
     */
    fun searchBarangays(query: String, inTown: String = "", inProvince: String = "", limit: Int = 20): List<Place> =
        normalize(inTown).let { town ->
            val province = normalize(inProvince)
            search(barangays, query, limit, pinned = 2) { e ->
                when {
                    town.isNotEmpty() && e.town == town -> 0
                    province.isNotEmpty() && e.province == province -> 1
                    e.place.province == BarangayResolver.PROVINCE -> 2
                    else -> 3
                }
            }
        }

    fun searchTowns(query: String, inProvince: String = "", limit: Int = 20): List<Place> =
        normalize(inProvince).let { province ->
            search(towns, query, limit, pinned = 1) { e ->
                when {
                    province.isNotEmpty() && e.province == province -> 0
                    e.place.province == BarangayResolver.PROVINCE -> 1
                    else -> 2
                }
            }
        }

    fun searchProvinces(query: String, limit: Int = 20): List<Place> = search(provinceEntries, query, limit) { 0 }

    /** The listed place with these names (spelling, case, accents and "City of" ignored), or null. */
    fun find(barangay: String, municipality: String, province: String): Place? =
        byKey["${normalize(barangay)}|${normalize(municipality)}|${normalize(province)}"]
            ?: townsFor(municipality, province).firstNotNullOfOrNull { town ->
                byKey["${normalize(barangay)}|${normalize(town.municipality)}|${normalize(town.province)}"]
            }

    /**
     * Snaps names from an online lookup (e.g. "Lahug / Cebu City / Central Visayas") to the listed
     * place, or null if there's no unambiguous match. Province may be a region, so the town decides.
     */
    fun match(area: Area): Place? {
        find(area.barangay, area.municipality, area.province)?.let { return it }
        val candidates = townsFor(area.municipality, area.province)
            .ifEmpty { townsByName[normalize(area.municipality)].orEmpty() }
            .mapNotNull { town -> byKey["${normalize(area.barangay)}|${normalize(town.municipality)}|${normalize(town.province)}"] }
        return candidates.singleOrNull()
    }

    /** Listed towns with this name, preferring those in [province] when that's a real province. */
    private fun townsFor(municipality: String, province: String): List<Place> {
        val all = townsByName[normalize(municipality)].orEmpty()
        val inProvince = all.filter { normalize(it.province) == normalize(province) }
        return inProvince.ifEmpty { if (all.size == 1) all else emptyList() }
    }

    private fun entry(place: Place, name: String, full: String): Entry {
        val key = searchForm(name)
        return Entry(place, key, normalize(name), key.split(' ').filter { it.isNotEmpty() }, searchForm(full))
    }

    /**
     * Groups below [pinned] (the town/province the other fields hold) come first whatever the match;
     * the rest are ordered by how well the name matches, then by group (Bukidnon before elsewhere).
     */
    private fun search(entries: List<Entry>, query: String, limit: Int, pinned: Int = 0, group: (Entry) -> Int): List<Place> {
        val q = searchForm(query)
        if (q.isEmpty()) return emptyList()
        val qWords = q.split(' ')
        return entries.asSequence()
            .mapNotNull { e ->
                val rank = when {
                    e.key == q || e.short == q -> 0
                    e.key.startsWith(q) || e.short.startsWith(q) -> 1
                    e.words.any { it.startsWith(q) } -> 2
                    e.key.contains(q) -> 3
                    qWords.all { w -> e.full.contains(w) } -> 4
                    else -> return@mapNotNull null
                }
                Triple(e, rank, group(e))
            }
            .sortedWith(
                compareBy(
                    { minOf(it.third, pinned) }, { it.second }, { it.third },
                    { it.first.place.barangay }, { it.first.place.municipality },
                )
            )
            .take(limit)
            .map { it.first.place }
            .toList()
    }

    companion object {
        const val ASSET_PATH = "geo/ph-places.txt"

        private val ACCENTS = Regex("\\p{Mn}+")
        private val NOISE = Regex("\\((pob\\.?|poblacion|capital)\\)|^city of |\\bcity\\b")
        private val NON_WORD = Regex("[^a-z0-9]+")

        /** Lowercase, accents stripped (Ñ → n), "City of"/"(Pob.)"/"(Capital)" dropped, punctuation → space. */
        fun normalize(s: String): String = NON_WORD.replace(NOISE.replace(plain(s), " "), " ").trim()

        /** Like [normalize] but keeps every word, so typing "pob" still finds "(Pob.)" barangays. */
        private fun searchForm(s: String): String = NON_WORD.replace(plain(s), " ").trim()

        private fun plain(s: String) = ACCENTS.replace(Normalizer.normalize(s.trim().lowercase(), Normalizer.Form.NFD), "")
    }
}
