package com.cornguard.app.ui.profile

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import com.cornguard.app.R
import com.cornguard.app.databinding.SheetEditProfileBinding
import com.cornguard.app.di.ServiceLocator
import com.cornguard.app.location.BarangayResolver
import com.cornguard.app.location.Area
import com.cornguard.app.ui.common.BarangayPickerBottomSheet
import com.cornguard.app.ui.common.AreaFields
import com.cornguard.app.ui.common.CornGuardBottomSheet
import com.cornguard.app.ui.common.runCatchingCancellable
import kotlinx.coroutines.launch

/**
 * "Edit Profile" sheet (caps 3 design): name and area fields saved through
 * [com.cornguard.app.data.repository.UserFarmRepository.updateUserProfile].
 */
class EditProfileBottomSheet : CornGuardBottomSheet() {

    private var _binding: SheetEditProfileBinding? = null
    private val binding get() = _binding!!
    private var areaFields: AreaFields? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetEditProfileBinding.inflate(inflater, container, false)
        // The design's edit sheet covers ~90% of the screen.
        binding.root.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (resources.displayMetrics.heightPixels * 0.9).toInt()
        )
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.editProfileCancel.setOnClickListener { dismiss() }
        binding.editProfileSave.setOnClickListener { save() }
        binding.editProfileName.doAfterTextChanged { text ->
            binding.editProfileAvatar.text = text?.trim()?.firstOrNull()?.uppercase() ?: ""
        }
        // The area is typed freely, anywhere. Inside Bukidnon the picker is the safe shortcut: it fills
        // the official barangay + municipality pair the outbreak map and alerts match on.
        val area = AreaFields(binding.editProfileBarangay, binding.editProfileMunicipality, binding.editProfileProvince)
        areaFields = area
        binding.editProfilePickArea.setOnClickListener { pickArea() }
        childFragmentManager.setFragmentResultListener(BarangayPickerBottomSheet.RESULT, viewLifecycleOwner) { _, result ->
            area.fill(
                Area(
                    result.getString(BarangayPickerBottomSheet.KEY_BARANGAY).orEmpty(),
                    result.getString(BarangayPickerBottomSheet.KEY_MUNICIPALITY).orEmpty(),
                    BarangayResolver.PROVINCE,
                )
            )
        }

        val user = ServiceLocator.authRepository.getCurrentUser() ?: return dismiss()
        viewLifecycleOwner.lifecycleScope.launch {
            val profile = runCatchingCancellable { ServiceLocator.userFarmRepository.getUserProfile(user.uid) }.getOrNull()
                ?: return@launch
            binding.editProfileName.setText(profile.displayName)
            area.fill(Area(profile.barangay.orEmpty(), profile.municipality.orEmpty(), profile.province.orEmpty()))
        }
    }

    private fun save() {
        val user = ServiceLocator.authRepository.getCurrentUser() ?: return
        val name = binding.editProfileName.text.toString().trim()
        if (name.isEmpty()) {
            showError(getString(R.string.auth_error_missing_fields))
            return
        }
        // Only a place from the list (or no place at all), so one place is never spelled two ways.
        val area = areaFields?.listedArea() ?: return
        val fields = mapOf(
            "display_name" to name,
            "barangay" to area.barangay,
            "municipality" to area.municipality,
            "province" to area.province
        )
        binding.editProfileProgress.visibility = View.VISIBLE
        binding.editProfileSave.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatchingCancellable { ServiceLocator.userFarmRepository.updateUserProfile(user.uid, fields) }
            binding.editProfileProgress.visibility = View.GONE
            binding.editProfileSave.isEnabled = true
            if (result.isSuccess) {
                setFragmentResult(ProfileFragment.RESULT_PROFILE_CHANGED, Bundle())
                dismiss()
            } else {
                showError(getString(R.string.edit_profile_save_failed))
            }
        }
    }

    private fun pickArea() {
        if (childFragmentManager.findFragmentByTag(BarangayPickerBottomSheet.TAG) != null) return
        BarangayPickerBottomSheet().show(childFragmentManager, BarangayPickerBottomSheet.TAG)
    }

    private fun showError(message: String) {
        binding.editProfileError.visibility = View.VISIBLE
        binding.editProfileError.text = message
    }

    override fun onDestroyView() {
        super.onDestroyView()
        areaFields = null
        _binding = null
    }

    companion object {
        const val TAG = "EditProfileBottomSheet"
    }
}
