package com.cornguard.app.ui.auth

import android.os.Bundle
import android.text.method.PasswordTransformationMethod
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.cornguard.app.R
import com.cornguard.app.databinding.FragmentAuthBinding
import com.cornguard.app.di.ServiceLocator
import com.cornguard.app.location.BarangayResolver
import com.cornguard.app.ui.common.BarangayPickerBottomSheet
import com.cornguard.app.ui.profile.FarmBoundaryFragment
import kotlinx.coroutines.launch

/**
 * Sign-in/registration, reached only from an online-only screen's "sign in required" prompt
 * (e.g. Community) — never from app launch. See [AuthViewModel] and
 * firebase/repositories/auth-repository-interface.md /
 * user-farm-repository-interface.md for the two-step registration this drives.
 */
class AuthFragment : Fragment() {

    private var _binding: FragmentAuthBinding? = null
    private val binding get() = _binding!!
    private val viewModel: AuthViewModel by viewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAuthBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.authToggleModeButton.setOnClickListener {
            if (viewModel.uiState.value.codeSentTo != null) {
                viewModel.resendCode()
                return@setOnClickListener
            }
            val newMode = if (viewModel.uiState.value.mode == AuthMode.SIGN_IN) AuthMode.REGISTER else AuthMode.SIGN_IN
            viewModel.setMode(newMode)
        }

        binding.passwordToggle.setOnClickListener { setPasswordVisible(!passwordVisible) }

        // Optional here (required later, before the first saved scan): walk the farm boundary now. It
        // is saved on the phone without an owner and goes to this account once it signs in.
        binding.authRecordFarmButton.setOnClickListener {
            findNavController().navigate(R.id.farmBoundaryFragment, FarmBoundaryFragment.argsForNewAccount())
        }

        // Barangay + municipality come from the boundary list as a pair (same picker as Edit
        // Profile), so a new account can't start with a mismatched area that scans then inherit.
        binding.barangayInput.setOnClickListener { pickArea() }
        binding.municipalityInput.setOnClickListener { pickArea() }
        childFragmentManager.setFragmentResultListener(BarangayPickerBottomSheet.RESULT, viewLifecycleOwner) { _, result ->
            binding.barangayInput.setText(result.getString(BarangayPickerBottomSheet.KEY_BARANGAY))
            binding.municipalityInput.setText(result.getString(BarangayPickerBottomSheet.KEY_MUNICIPALITY))
            binding.provinceInput.setText(BarangayResolver.PROVINCE)
        }

        binding.authSkipButton.setOnClickListener {
            if (viewModel.uiState.value.codeSentTo != null) {
                binding.codeInput.text = null
                viewModel.cancelCode()
            } else {
                findNavController().popBackStack()
            }
        }

        binding.authSubmitButton.setOnClickListener {
            if (viewModel.uiState.value.codeSentTo != null) {
                viewModel.verifyCode(binding.codeInput.text.toString())
                return@setOnClickListener
            }
            when (viewModel.uiState.value.mode) {
                AuthMode.SIGN_IN -> viewModel.signIn(
                    binding.emailInput.text.toString().trim(),
                    binding.passwordInput.text.toString()
                )
                AuthMode.REGISTER -> viewModel.register(
                    displayName = binding.displayNameInput.text.toString().trim(),
                    email = binding.emailInput.text.toString().trim(),
                    password = binding.passwordInput.text.toString(),
                    barangay = binding.barangayInput.text.toString().trim(),
                    municipality = binding.municipalityInput.text.toString().trim(),
                    province = binding.provinceInput.text.toString().trim()
                )
            }
        }

        observeUiState()
        observeRecordedFarms()
    }

    /** "Farm boundary recorded" once one is waiting for the new account. */
    private fun observeRecordedFarms() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                ServiceLocator.farmRepository.observeUnownedCount().collect { count ->
                    val b = _binding ?: return@collect
                    b.authFarmStatus.text = if (count > 0) {
                        resources.getQuantityString(R.plurals.auth_farm_recorded, count, count)
                    } else {
                        getString(R.string.auth_farm_optional)
                    }
                    b.authRecordFarmButton.setText(if (count > 0) R.string.auth_record_another_farm_action else R.string.auth_record_farm_action)
                }
            }
        }
    }

    private fun pickArea() {
        if (childFragmentManager.findFragmentByTag(BarangayPickerBottomSheet.TAG) == null) {
            BarangayPickerBottomSheet().show(childFragmentManager, BarangayPickerBottomSheet.TAG)
        }
    }

    private var passwordVisible = false

    /** Shows or hides the typed password (eye button), keeping the cursor where it was. */
    private fun setPasswordVisible(visible: Boolean) {
        passwordVisible = visible
        val input = binding.passwordInput
        val cursor = input.selectionEnd
        // Toggle only the dot masking (not the input type) so the font stays the same.
        input.transformationMethod = if (visible) null else PasswordTransformationMethod.getInstance()
        input.setSelection(cursor.coerceIn(0, input.length()))
        binding.passwordToggle.setImageResource(if (visible) R.drawable.ic_visibility_off else R.drawable.ic_visibility)
        binding.passwordToggle.contentDescription =
            getString(if (visible) R.string.auth_hide_password else R.string.auth_show_password)
    }

    private fun observeUiState() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state -> render(state) }
            }
        }
    }

    private fun render(state: AuthUiState) {
        val awaitingCode = state.codeSentTo != null
        binding.codeInput.visibility = if (awaitingCode) View.VISIBLE else View.GONE
        binding.codeNote.visibility = if (awaitingCode) View.VISIBLE else View.GONE
        binding.emailInput.visibility = if (awaitingCode) View.GONE else View.VISIBLE
        binding.passwordFrame.visibility = if (awaitingCode) View.GONE else View.VISIBLE
        if (awaitingCode) renderCodeStep(state) else renderForm(state)

        binding.authProgress.visibility = if (state.isLoading) View.VISIBLE else View.GONE
        binding.authSubmitButton.isEnabled = !state.isLoading

        if (state.errorMessage != null) {
            binding.authError.visibility = View.VISIBLE
            binding.authError.text = when (state.errorMessage) {
                AuthViewModel.MISSING_FIELDS -> getString(R.string.auth_error_missing_fields)
                AuthViewModel.BAD_CODE -> getString(R.string.auth_error_bad_code)
                else -> state.errorMessage
            }
        } else {
            binding.authError.visibility = View.GONE
        }

        if (state.completed) {
            findNavController().popBackStack()
        }
    }

    /** "Check your email": code field, Verify, Send a new code (after 60 s), Use a different email. */
    private fun renderCodeStep(state: AuthUiState) {
        binding.authTitle.setText(R.string.auth_title_code)
        binding.authSubtitle.text = getString(R.string.auth_code_sent, state.codeSentTo)
        binding.codeNote.setText(if (state.codeResent) R.string.auth_code_resent else R.string.auth_code_note)
        binding.authSubmitButton.setText(R.string.auth_verify_action)
        binding.authToggleModeButton.text = if (state.resendSeconds > 0) {
            getString(R.string.auth_resend_wait, state.resendSeconds)
        } else {
            getString(R.string.auth_resend_action)
        }
        binding.authToggleModeButton.isEnabled = state.resendSeconds == 0 && !state.isLoading
        binding.authSkipButton.setText(R.string.auth_use_other_email)
        listOf(binding.displayNameInput, binding.barangayInput, binding.municipalityInput, binding.provinceInput, binding.authFarmGroup)
            .forEach { it.visibility = View.GONE }
    }

    private fun renderForm(state: AuthUiState) {
        binding.authSubtitle.setText(R.string.auth_subtitle)
        binding.authSkipButton.setText(R.string.auth_skip_action)
        binding.authToggleModeButton.isEnabled = true
        val isRegister = state.mode == AuthMode.REGISTER
        binding.authTitle.setText(if (isRegister) R.string.auth_title_register else R.string.auth_title_signin)
        binding.authSubmitButton.setText(if (isRegister) R.string.auth_register_action else R.string.auth_signin_action)
        binding.authToggleModeButton.setText(
            if (isRegister) R.string.auth_toggle_to_signin else R.string.auth_toggle_to_register
        )

        val registerFieldsVisibility = if (isRegister) View.VISIBLE else View.GONE
        binding.displayNameInput.visibility = registerFieldsVisibility
        binding.barangayInput.visibility = registerFieldsVisibility
        binding.municipalityInput.visibility = registerFieldsVisibility
        binding.provinceInput.visibility = registerFieldsVisibility
        binding.authFarmGroup.visibility = registerFieldsVisibility
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
