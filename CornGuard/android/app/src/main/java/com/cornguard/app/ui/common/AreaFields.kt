package com.cornguard.app.ui.common

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AutoCompleteTextView
import android.widget.BaseAdapter
import android.widget.Filter
import android.widget.Filterable
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.cornguard.app.R
import com.cornguard.app.di.ServiceLocator
import com.cornguard.app.location.Area
import com.cornguard.app.location.PhPlaces

/**
 * Barangay / Municipality / Province fields with a type-ahead list of real places (the bundled
 * Philippine list, [PhPlaces]), so the same place is always spelled the same way. Picking a
 * barangay fills all three fields; picking a town fills town and province. Used on Create Account,
 * Edit Profile and the farm screen. Saving goes through [listedArea], which only accepts a place
 * from the list.
 */
class AreaFields(
    private val barangay: AutoCompleteTextView,
    private val municipality: AutoCompleteTextView,
    private val province: AutoCompleteTextView,
    /** Any change, typed or picked. */
    private val onChanged: (Area) -> Unit = {},
) {
    private enum class Kind { BARANGAY, TOWN, PROVINCE }

    // Read by the filters on their background thread.
    @Volatile private var townText = ""
    @Volatile private var provinceText = ""
    private var filling = false

    init {
        // Load the list off the main thread before the first letter is typed.
        Thread { ServiceLocator.phPlaces }.start()
        setUp(barangay, Kind.BARANGAY)
        setUp(municipality, Kind.TOWN)
        setUp(province, Kind.PROVINCE)
    }

    val area: Area
        get() = Area(barangay.text.toString().trim(), municipality.text.toString().trim(), province.text.toString().trim())

    /** Puts [area] in the fields without opening the list. */
    fun fill(area: Area) {
        filling = true
        listOf(barangay to area.barangay, municipality to area.municipality, province to area.province)
            .forEach { (field, value) -> if (field.text.toString() != value) field.setText(value, false) }
        filling = false
        townText = area.municipality
        provinceText = area.province
    }

    /**
     * The fields as a listed place, with the list's spelling; an all-blank area as is. Null when
     * they don't name a listed place: the barangay field then says to pick from the list.
     */
    fun listedArea(): Area? {
        val typed = area
        if (typed.barangay.isEmpty() && typed.municipality.isEmpty() && typed.province.isEmpty()) return typed
        val place = ServiceLocator.phPlaces.find(typed.barangay, typed.municipality, typed.province)
        if (place == null) {
            barangay.error = barangay.context.getString(R.string.area_not_in_list)
            barangay.requestFocus()
            return null
        }
        fill(place.area)
        return place.area
    }

    private fun setUp(field: AutoCompleteTextView, kind: Kind) {
        field.threshold = if (kind == Kind.PROVINCE) 1 else 2
        field.setDropDownBackgroundResource(R.drawable.bg_dropdown)
        field.setAdapter(PlaceAdapter(field.context, kind))
        field.setOnItemClickListener { parent, _, position, _ ->
            val place = parent.getItemAtPosition(position) as PhPlaces.Place
            barangay.error = null
            when (kind) {
                Kind.BARANGAY -> fill(place.area)
                Kind.TOWN -> fill(Area(area.barangay, place.municipality, place.province))
                Kind.PROVINCE -> fill(Area(area.barangay, area.municipality, place.province))
            }
            onChanged(area)
        }
        field.doAfterTextChanged {
            townText = municipality.text.toString()
            provinceText = province.text.toString()
            if (!filling) {
                barangay.error = null
                onChanged(area)
            }
        }
    }

    private inner class PlaceAdapter(context: Context, private val kind: Kind) : BaseAdapter(), Filterable {
        private val inflater = LayoutInflater.from(context)
        private var items: List<PhPlaces.Place> = emptyList()

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: inflater.inflate(R.layout.item_place_suggestion, parent, false)
            val place = items[position]
            val (name, where) = when (kind) {
                Kind.BARANGAY -> place.barangay to "${place.municipality}, ${place.province}"
                Kind.TOWN -> place.municipality to place.province
                Kind.PROVINCE -> place.province to ""
            }
            view.findViewById<TextView>(R.id.placeName).text = name
            view.findViewById<TextView>(R.id.placeWhere).apply {
                text = where
                visibility = if (where.isEmpty()) View.GONE else View.VISIBLE
            }
            return view
        }

        override fun getFilter(): Filter = object : Filter() {
            override fun performFiltering(constraint: CharSequence?): FilterResults {
                val q = constraint?.toString().orEmpty()
                val places = ServiceLocator.phPlaces
                val found = when (kind) {
                    Kind.BARANGAY -> places.searchBarangays(q, townText, provinceText)
                    Kind.TOWN -> places.searchTowns(q, provinceText)
                    Kind.PROVINCE -> places.searchProvinces(q)
                }
                return FilterResults().apply { values = found; count = found.size }
            }

            @Suppress("UNCHECKED_CAST")
            override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
                items = (results?.values as? List<PhPlaces.Place>).orEmpty()
                if (items.isEmpty()) notifyDataSetInvalidated() else notifyDataSetChanged()
            }

            override fun convertResultToString(resultValue: Any?): CharSequence {
                val place = resultValue as? PhPlaces.Place ?: return ""
                return when (kind) {
                    Kind.BARANGAY -> place.barangay
                    Kind.TOWN -> place.municipality
                    Kind.PROVINCE -> place.province
                }
            }
        }
    }
}
