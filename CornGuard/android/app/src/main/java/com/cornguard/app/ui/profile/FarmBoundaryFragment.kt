package com.cornguard.app.ui.profile

import android.annotation.SuppressLint
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.activity.OnBackPressedCallback
import androidx.core.os.bundleOf
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import com.cornguard.app.BuildConfig
import com.cornguard.app.R
import com.cornguard.app.databinding.FragmentFarmBoundaryBinding
import com.cornguard.app.di.ServiceLocator
import com.cornguard.app.location.Area
import com.cornguard.app.location.BarangayResolver
import com.cornguard.app.location.BoundaryRecording
import com.cornguard.app.permissions.LocationAccessGate
import com.cornguard.app.ui.common.BarangayPickerBottomSheet
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * My Farms: record a farm by walking its edge with GPS. Start at a corner, tap Start, walk all the
 * way round, tap Stop back at the start; the app closes the shape, works out its area and where it
 * is (bundled Bukidnon boundaries offline, an online lookup elsewhere; the farmer can correct it),
 * and the farmer names and saves it. Saved on the phone first
 * (FarmRepository), so it works without internet and uploads later (data.sync.FarmSync).
 *
 * The screen stays on while recording: Android stops GPS updates to a screen-off app without a
 * foreground service, which would cut corners off the farm.
 *
 * Opened from My Farms and from Scan (a signed-in farmer needs a farm to scan), and, optionally,
 * from the Create Account form ([ARG_FOR_NEW_ACCOUNT]); there the farm is saved without an owner and
 * goes to the new account when it signs in.
 */
class FarmBoundaryFragment : Fragment() {

    private var _binding: FragmentFarmBoundaryBinding? = null
    private val binding get() = _binding!!
    private val viewModel: FarmBoundaryViewModel by viewModels()

    private val forNewAccount: Boolean get() = arguments?.getBoolean(ARG_FOR_NEW_ACCOUNT) == true
    private var pageReady = false
    private var drawnPoints = -1
    private var drawnPhase: BoundaryPhase? = null

    // Needs *precise* location: "approximate" is kilometres off, useless for a field edge. The gate
    // explains that before the system prompt and leads to Settings if it was turned off for good.
    private val locationGate = LocationAccessGate(this)

    // Back while walking asks before throwing the walk away.
    private val confirmLeaveOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = confirmLeave()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentFarmBoundaryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!forNewAccount && ServiceLocator.authRepository.getCurrentUser() == null) {
            findNavController().popBackStack()
            return
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, confirmLeaveOnBack)
        binding.farmBoundaryBack.setOnClickListener {
            if (confirmLeaveOnBack.isEnabled) confirmLeave() else findNavController().popBackStack()
        }
        binding.farmBoundaryMain.setOnClickListener { onMainClicked() }
        binding.farmBoundaryRestart.setOnClickListener {
            viewModel.reset()
            binding.farmBoundaryName.text = null
            fillingArea = true
            listOf(binding.farmBoundaryBarangay, binding.farmBoundaryMunicipality, binding.farmBoundaryProvince)
                .forEach { it.text = null }
            fillingArea = false
        }
        binding.farmBoundaryName.doAfterTextChanged { render(viewModel.state.value) }
        val b = binding
        // Where the farm is: filled in after Stop, corrected by typing or (inside Bukidnon) the picker.
        listOf(b.farmBoundaryBarangay, b.farmBoundaryMunicipality, b.farmBoundaryProvince).forEach { field ->
            field.doAfterTextChanged { if (!fillingArea) viewModel.chooseArea(typedArea()) }
        }
        binding.farmBoundaryPickArea.setOnClickListener {
            if (childFragmentManager.findFragmentByTag(BarangayPickerBottomSheet.TAG) == null) {
                BarangayPickerBottomSheet().show(childFragmentManager, BarangayPickerBottomSheet.TAG)
            }
        }
        childFragmentManager.setFragmentResultListener(BarangayPickerBottomSheet.RESULT, viewLifecycleOwner) { _, result ->
            viewModel.chooseArea(
                Area(
                    result.getString(BarangayPickerBottomSheet.KEY_BARANGAY).orEmpty(),
                    result.getString(BarangayPickerBottomSheet.KEY_MUNICIPALITY).orEmpty(),
                    BarangayResolver.PROVINCE,
                )
            )
        }
        setUpWebView()

        if (hasLocationAccess()) {
            viewModel.preview()
        } else if (savedInstanceState == null) {
            // Opened from Profile without location yet: ask right away, not only at Start.
            locationGate.request { viewModel.preview() }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { render(it) }
            }
        }
    }

    private fun hasLocationAccess() = locationGate.hasPreciseLocation()

    override fun onResume() {
        super.onResume()
        // Back from Settings with location now allowed: show where the farmer is.
        if (hasLocationAccess() && viewModel.state.value.phase == BoundaryPhase.READY) viewModel.preview()
    }

    private fun onMainClicked() {
        when (viewModel.state.value.phase) {
            BoundaryPhase.READY -> startIfReady()
            BoundaryPhase.RECORDING -> viewModel.stop()
            BoundaryPhase.STOPPED -> save()
            BoundaryPhase.SAVED -> Unit
        }
    }

    private fun startIfReady() {
        hideError()
        locationGate.request {
            val b = _binding ?: return@request
            if (viewModel.state.value.phase != BoundaryPhase.READY) return@request
            viewModel.start()
            b.farmBoundaryWebView.evaluateJavascript("window.followMe && window.followMe()", null)
        }
    }

    private fun save() {
        val name = binding.farmBoundaryName.text.toString().trim()
        if (name.isEmpty()) return
        val owner = if (forNewAccount) null else ServiceLocator.authRepository.getCurrentUser()?.uid
        if (!forNewAccount && owner == null) return
        viewLifecycleOwner.lifecycleScope.launch {
            // Same cap as the backend (users.createFarm MAX_FARMS).
            val count = ServiceLocator.farmRepository.getFarms(owner).size
            if (!forNewAccount && count >= MAX_FARMS) {
                showError(getString(R.string.profile_farms_limit))
                return@launch
            }
            viewModel.save(owner, name)
        }
    }

    private fun render(state: BoundaryUiState) {
        val b = _binding ?: return
        val recording = state.phase == BoundaryPhase.RECORDING
        confirmLeaveOnBack.isEnabled = recording || (state.phase == BoundaryPhase.STOPPED && state.points.isNotEmpty())
        keepScreenOn(recording)

        b.farmBoundaryInstructions.setText(
            when (state.phase) {
                BoundaryPhase.READY -> R.string.farm_boundary_instructions_ready
                BoundaryPhase.RECORDING -> R.string.farm_boundary_instructions_recording
                BoundaryPhase.STOPPED, BoundaryPhase.SAVED -> R.string.farm_boundary_instructions_stopped
            }
        )

        b.farmBoundaryStats.visibility = if (state.phase == BoundaryPhase.READY) View.GONE else View.VISIBLE
        b.farmBoundaryStats.text = getString(
            R.string.farm_boundary_stats, state.points.size, state.walkedM.toInt(), formatHectares(state.areaSqM)
        )

        b.farmBoundaryGps.text = when {
            state.gpsFailed -> getString(R.string.farm_boundary_gps_failed)
            state.phase == BoundaryPhase.STOPPED || state.phase == BoundaryPhase.SAVED -> getString(R.string.farm_boundary_gps_off)
            !state.satellite && state.accuracyM != null -> getString(
                if (state.slowGps) R.string.farm_boundary_gps_rough_slow else R.string.farm_boundary_gps_rough,
                state.accuracyM.toInt()
            )
            !state.satellite -> getString(
                if (state.slowGps) R.string.farm_boundary_gps_searching_slow else R.string.farm_boundary_gps_waiting
            )
            state.accuracyM != null && state.accuracyM > BoundaryRecording.MAX_ACCURACY_M ->
                getString(R.string.farm_boundary_gps_weak, state.accuracyM.toInt())
            state.accuracyM != null -> getString(R.string.farm_boundary_gps_good, state.accuracyM.toInt())
            else -> getString(R.string.farm_boundary_gps_waiting)
        }

        val stopped = state.phase == BoundaryPhase.STOPPED
        val canName = stopped && state.problem == null && !state.resolving && state.area != null
        b.farmBoundarySaveGroup.visibility = if (canName) View.VISIBLE else View.GONE
        state.area?.let { showArea(it) }
        b.farmBoundaryAreaStatus.setText(
            if (state.areaNotFound) R.string.farm_boundary_area_not_found else R.string.farm_boundary_area_label
        )

        val error = when {
            !stopped -> null
            state.problem == BoundaryRecording.Problem.TOO_FEW_POINTS -> getString(R.string.farm_boundary_too_few)
            state.problem == BoundaryRecording.Problem.TOO_SMALL -> getString(R.string.farm_boundary_too_small)
            state.problem == BoundaryRecording.Problem.TOO_LARGE -> getString(R.string.farm_boundary_too_large)
            state.resolving && state.problem == null -> getString(R.string.farm_boundary_area_looking_up)
            state.saveFailed -> getString(R.string.farm_boundary_save_failed)
            state.gapToStartM > GAP_WARNING_M -> getString(R.string.farm_boundary_gap_note, state.gapToStartM.toInt())
            else -> null
        }
        if (error != null) showError(error) else if (stopped) hideError()

        b.farmBoundaryRestart.visibility = if (state.phase == BoundaryPhase.READY) View.GONE else View.VISIBLE
        b.farmBoundaryRestart.isEnabled = !state.saving
        b.farmBoundaryMain.setText(
            when (state.phase) {
                BoundaryPhase.READY -> R.string.farm_boundary_start
                BoundaryPhase.RECORDING -> R.string.farm_boundary_stop
                else -> R.string.farm_boundary_save
            }
        )
        b.farmBoundaryMain.isEnabled = when (state.phase) {
            BoundaryPhase.STOPPED -> canName && !state.saving && b.farmBoundaryName.text.toString().isNotBlank() &&
                state.area?.isComplete == true
            BoundaryPhase.SAVED -> false
            else -> true
        }

        drawOnMap(state)
        if (state.phase == BoundaryPhase.SAVED) onSaved()
    }

    /** Set while the fields are filled from the state, so it isn't echoed back as a correction. */
    private var fillingArea = false

    private fun typedArea() = Area(
        binding.farmBoundaryBarangay.text.toString(),
        binding.farmBoundaryMunicipality.text.toString(),
        binding.farmBoundaryProvince.text.toString(),
    )

    /** Puts [area] in the three fields, leaving any that already match alone (keeps the cursor). */
    private fun showArea(area: Area) {
        val b = _binding ?: return
        fillingArea = true
        listOf(
            b.farmBoundaryBarangay to area.barangay,
            b.farmBoundaryMunicipality to area.municipality,
            b.farmBoundaryProvince to area.province,
        ).forEach { (field, value) -> if (field.text.toString() != value) field.setText(value) }
        fillingArea = false
    }

    private fun drawOnMap(state: BoundaryUiState) {
        if (!pageReady) return
        val web = _binding?.farmBoundaryWebView ?: return
        state.position?.let { p ->
            if (state.phase == BoundaryPhase.READY || state.phase == BoundaryPhase.RECORDING) {
                web.evaluateJavascript("window.setMe(${p.lat}, ${p.lng}, ${state.accuracyM ?: 0f})", null)
            }
        }
        if (state.points.size == drawnPoints && state.phase == drawnPhase) return
        drawnPoints = state.points.size
        drawnPhase = state.phase
        val json = state.points.joinToString(",", "[", "]") { "[${it.lat},${it.lng}]" }
        val closed = state.phase == BoundaryPhase.STOPPED || state.phase == BoundaryPhase.SAVED
        web.evaluateJavascript("window.setTrack($json, $closed)", null)
    }

    private var savedHandled = false

    private fun onSaved() {
        if (savedHandled) return
        savedHandled = true
        val nav = findNavController()
        nav.previousBackStackEntry?.savedStateHandle?.set(RESULT_FARM_RECORDED, true)
        nav.popBackStack()
    }

    private fun confirmLeave() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.farm_boundary_leave_title)
            .setMessage(R.string.farm_boundary_leave_message)
            .setNegativeButton(R.string.farm_boundary_keep_walking, null)
            .setPositiveButton(R.string.farm_boundary_discard) { _, _ -> findNavController().popBackStack() }
            .show()
    }

    private fun keepScreenOn(on: Boolean) {
        val window = activity?.window ?: return
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun formatHectares(areaSqM: Double) = String.format(Locale.US, "%.2f", areaSqM / 10_000)

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUpWebView() {
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(requireContext()))
            .build()
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        binding.farmBoundaryWebView.apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClientCompat() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    assetLoader.shouldInterceptRequest(request.url)

                // A dead renderer can't be reused: drop the map, keep recording (GPS is in the ViewModel).
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    pageReady = false
                    view.visibility = View.GONE
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    Log.d(BRIDGE_NAME, "${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                    return true
                }
            }
            addJavascriptInterface(Bridge(), BRIDGE_NAME)
            loadUrl(PAGE_URL)
        }
    }

    /** Called from the page (on a WebView thread). */
    private inner class Bridge {
        @JavascriptInterface
        fun onReady() {
            _binding?.farmBoundaryWebView?.post {
                pageReady = true
                drawnPoints = -1
                render(viewModel.state.value)
            }
        }
    }

    private fun showError(message: String) {
        val b = _binding ?: return
        b.farmBoundaryError.text = message
        b.farmBoundaryError.visibility = View.VISIBLE
    }

    private fun hideError() {
        _binding?.farmBoundaryError?.visibility = View.GONE
    }

    override fun onDestroyView() {
        keepScreenOn(false)
        _binding?.farmBoundaryWebView?.apply {
            removeJavascriptInterface(BRIDGE_NAME)
            destroy()
        }
        super.onDestroyView()
        _binding = null
        pageReady = false
    }

    companion object {
        /** Set on the previous screen's saved state when a farm was saved (Create Account, Scan). */
        const val RESULT_FARM_RECORDED = "farm_recorded"
        private const val ARG_FOR_NEW_ACCOUNT = "forNewAccount"
        /** Farms per account; KEEP IN SYNC with backend/convex/users.ts MAX_FARMS. */
        const val MAX_FARMS = 5
        /** Stopping farther than this from the start gets a note that the gap is closed with a straight line. */
        private const val GAP_WARNING_M = 30.0
        private const val BRIDGE_NAME = "CornGuardFarmBoundary"
        private const val PAGE_URL = "https://appassets.androidplatform.net/assets/map/farm-boundary.html"

        fun argsForNewAccount() = bundleOf(ARG_FOR_NEW_ACCOUNT to true)
    }
}
