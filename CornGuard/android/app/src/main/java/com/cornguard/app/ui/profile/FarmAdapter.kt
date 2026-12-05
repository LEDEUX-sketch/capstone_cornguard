package com.cornguard.app.ui.profile

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import java.util.Locale
import com.cornguard.app.R
import com.cornguard.app.data.model.Farm
import com.cornguard.app.databinding.ItemFarmBinding

/** My Farms rows: name, barangay, area, upload status, and a remove button ([onRemove]). */
class FarmAdapter(private val onRemove: (Farm) -> Unit) : ListAdapter<Farm, FarmAdapter.ViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemFarmBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val farm = getItem(position)
        holder.binding.farmName.text = farm.farmNameOrLabel
        val context = holder.binding.root.context
        holder.binding.farmLocation.text = listOfNotNull(
            "${farm.barangay}, ${farm.municipality}",
            farm.areaSqM?.let { context.getString(R.string.farm_area_hectares, String.format(Locale.US, "%.2f", it / 10_000)) },
            when {
                !farm.hasBoundary -> context.getString(R.string.farm_no_boundary)
                !farm.isUploaded && farm.syncError != null -> context.getString(R.string.farm_upload_failed, farm.syncError)
                !farm.isUploaded -> context.getString(R.string.farm_waiting_upload)
                else -> null
            }
        ).joinToString(" · ")
        holder.binding.farmRemove.setOnClickListener { onRemove(farm) }
    }

    class ViewHolder(val binding: ItemFarmBinding) : RecyclerView.ViewHolder(binding.root)

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Farm>() {
            override fun areItemsTheSame(old: Farm, new: Farm) = old.farmId == new.farmId
            override fun areContentsTheSame(old: Farm, new: Farm) = old == new
        }
    }
}
