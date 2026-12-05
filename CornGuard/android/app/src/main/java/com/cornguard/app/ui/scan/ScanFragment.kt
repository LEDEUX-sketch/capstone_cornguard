package com.cornguard.app.ui.scan

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.text.HtmlCompat
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.cornguard.app.R
import com.cornguard.app.data.local.db.entity.DiagnosisRecordEntity
import com.cornguard.app.data.model.Farm
import com.cornguard.app.databinding.FragmentScanBinding
import com.cornguard.app.di.ServiceLocator
import com.cornguard.app.location.GeoPoint
import com.cornguard.app.model.CornGateResult
import com.cornguard.app.model.DetectionResult
import com.cornguard.app.model.ModelNotReadyException
import com.cornguard.app.model.checkAll
import com.cornguard.app.permissions.AppPermission
import com.cornguard.app.ui.common.TimeFormat
import com.cornguard.app.ui.common.runCatchingCancellable
import com.cornguard.app.ui.result.ResultBottomSheet
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Camera capture, classification, and local save. Entirely offline. Classification goes through
 * [ServiceLocator.cornLeafClassifier] — the bundled trained TFLite model, or
 * [com.cornguard.app.model.PlaceholderCornLeafClassifier] if its assets are missing, in which case
 * [ModelNotReadyException] must be surfaced honestly, never papered over with a fabricated result
 * (claude/15_CLAUDE.md Model Rule). Images are decoded via [ScanImageDecoder] (downsampled, EXIF-upright).
 * Before classification, [ServiceLocator.cornGate] rejects photos that aren't corn leaves; those
 * show a "try again" message and are not saved.
 *
 * Photos come from the camera only (no gallery), so every saved scan has a real time and place:
 *  - A signed-in farmer must have recorded at least one farm by walking its boundary
 *    (FarmBoundaryFragment), and every photo needs a fresh GPS fix ([ServiceLocator.locationHelper],
 *    GPS works offline). No fix = the photo is refused. The time is the moment the photo came back
 *    from the camera.
 *  - Within [NEAR_FARM_M] of a farm's boundary (fields aren't always walkable, so the farmer can stand
 *    at the edge), the scan is filed at that farm. Farther than that, it is still analysed and kept
 *    in History, but marked [DiagnosisRecordEntity.outsideFarm]: it isn't from their farm, so it can
 *    never be shared or uploaded.
 *  - A guest (signed out) can scan without any of that, but nothing is saved: the result is shown
 *    and then gone ([ResultBottomSheet.newPreview]).
 *
 * The camera opens by itself when the Scan tab is opened ([cameraAutoOpened]); the button reopens it.
 *
 * In-app camera with a fixed leaf box ([LeafCameraController], [LeafBoxOverlayView]): the farmer puts
 * one leaf in a square at the centre of the preview. A few times a second the box is checked live:
 * the corn gate ("Corn leaf detected") and photo quality ([LeafQuality]: sharpness,
 * light, glare, holding still), with unclear parts of the box shaded and one hint shown. Anything
 * that isn't corn is ignored: no shading or photo advice, only "Looking for a corn leaf…", and a
 * photo that fails the corn check after it is taken is deleted while the camera keeps looking
 * (no error, nothing analysed or saved). There is no
 * shutter button: once the checks pass on a few checks in a row ([AutoCapture]), the photo is taken
 * by itself. The corn gate checks both the whole view and the box (a close-up alone lets other
 * plants' leaves through, see [checkAll]). Only the box is classified and saved, because soil, sky and hands
 * in the frame make the model call healthy leaves diseased (ML_V5_FIELD_RETRAINING.md §9). The box is
 * fixed on purpose: the models classify an image, they can't find leaves, and a close-up of one leaf
 * is what they were trained on.
 *
 * Fallback: if the in-app camera can't open, the phone's camera app is used and the farmer moves a
 * square box ([LeafFrameView]) onto one leaf; there the gate checks the whole photo, as before.
 */
class ScanFragment : Fragment() {

    private var _binding: FragmentScanBinding? = null
    private val binding get() = _binding!!

    private var pendingCameraUri: Uri? = null

    /** The photo shown in the frame-the-leaf step; null when the step is closed. */
    private var framingPhoto: Bitmap? = null

    /** When and where the photo in the frame step was taken. */
    private var capture: Capture? = null

    /** The in-app camera; null until first opened, or if its config can't be read (then: fallback). */
    private var camera: LeafCameraController? = null
    private var captureConfig: CaptureConfig? = null
    private var autoCapture: AutoCapture? = null

    /**
     * Opening the Scan tab (bottom bar or Home's "Scan corn leaf") opens the camera at once, with
     * the same checks as the button. Once per visit: back from a screen opened from here (record a
     * farm, profile) shows the Scan screen, and the button reopens the camera.
     */
    private var cameraAutoOpened = false

    // System Back while the camera is open closes it instead of leaving the Scan tab.
    private val closeCameraOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeLiveCamera()
    }

    // System Back while framing closes the step instead of leaving the Scan tab.
    private val closeFrameStepOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = hideFrameStep()
    }

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) onCameraClicked() else showError(getString(R.string.scan_permission_denied_camera))
        }

    // Signed in, location is required: every saved scan carries where it was taken.
    private val locationPermissionLauncher =
        // Precise location only: "approximate" can't tell which farm the photo was taken at.
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (ServiceLocator.permissionManager.isGranted(AppPermission.LOCATION)) onCameraClicked()
            else showError(getString(R.string.scan_location_required))
        }

    private val takePictureLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            val uri = pendingCameraUri
            if (success && uri != null) handlePhotoTaken(uri, System.currentTimeMillis())
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentScanBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Scan is a bottom-bar tab: no Back arrow (the tabs and system Back navigate).
        binding.scanBackButton.visibility = View.GONE
        binding.scanCameraButton.setOnClickListener { onCameraClicked() }
        binding.scanFrameAnalyzeButton.setOnClickListener { onAnalyzeFramed() }
        binding.scanFrameRetakeButton.setOnClickListener { hideFrameStep() }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, closeFrameStepOnBack)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, closeCameraOnBack)
        binding.scanCameraClose.setOnClickListener { closeLiveCamera() }
        binding.scanArea.setOnClickListener {
            val signedIn = ServiceLocator.authRepository.getCurrentUser() != null
            findNavController().navigate(if (signedIn) R.id.profileFragment else R.id.authFragment)
        }
    }

    override fun onResume() {
        super.onResume()
        renderArea()
        if (!cameraAutoOpened) {
            cameraAutoOpened = true
            // After the next layout pass, so the camera preview has a size.
            view?.post { if (_binding != null && isResumed) onCameraClicked() }
        }
    }

    // The camera is released when the app goes to the background; the farmer reopens it.
    override fun onPause() {
        super.onPause()
        if (_binding?.scanCameraLayer?.visibility == View.VISIBLE) closeLiveCamera()
    }

    /** Guest mode, "record your farm first", or the farms photos are checked against. */
    private fun renderArea() {
        val user = ServiceLocator.authRepository.getCurrentUser()
        viewLifecycleOwner.lifecycleScope.launch {
            val farms = user?.let { scannableFarms(it.uid) }.orEmpty()
            val b = _binding ?: return@launch
            val ready = user != null && farms.isNotEmpty()
            b.scanArea.text = when {
                user == null -> getText(R.string.scan_area_guest)
                farms.isEmpty() -> getText(R.string.scan_area_no_farm)
                else -> HtmlCompat.fromHtml(
                    resources.getQuantityString(R.plurals.scan_area_farms, farms.size, NEAR_FARM_M.toInt(), farms.size),
                    HtmlCompat.FROM_HTML_MODE_LEGACY
                )
            }
            b.scanArea.setOnClickListener {
                findNavController().navigate(
                    when {
                        user == null -> R.id.authFragment
                        farms.isEmpty() -> R.id.farmBoundaryFragment
                        else -> R.id.profileFragment
                    }
                )
            }
            val color = ContextCompat.getColor(requireContext(), if (ready || user == null) R.color.cg_accent_green else R.color.cg_warning)
            b.scanArea.setTextColor(color)
            TextViewCompat.setCompoundDrawableTintList(b.scanArea, ColorStateList.valueOf(color))
        }
    }

    private suspend fun scannableFarms(uid: String): List<Farm> =
        runCatchingCancellable { ServiceLocator.farmRepository.getFarms(uid) }.getOrDefault(emptyList()).filter { it.hasBoundary }

    /** Checks everything a photo needs *before* opening the camera, so no photo is taken for nothing. */
    private fun onCameraClicked() {
        clearError()
        val user = ServiceLocator.authRepository.getCurrentUser()
        if (user == null) {
            openCameraIfAllowed()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            if (scannableFarms(user.uid).isEmpty()) {
                askToRecordFarm()
                return@launch
            }
            if (!ServiceLocator.permissionManager.isGranted(AppPermission.LOCATION)) {
                locationPermissionLauncher.launch(AppPermission.LOCATION.manifestPermissions.toTypedArray())
                return@launch
            }
            if (!ServiceLocator.locationHelper.isLocationEnabled()) {
                showError(getString(R.string.scan_location_off))
                return@launch
            }
            openCameraIfAllowed()
        }
    }

    private fun askToRecordFarm() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.scan_need_farm_title)
            .setMessage(R.string.scan_need_farm_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.scan_need_farm_action) { _, _ -> findNavController().navigate(R.id.farmBoundaryFragment) }
            .show()
    }

    private fun openCameraIfAllowed() {
        if (ServiceLocator.permissionManager.isGranted(AppPermission.CAMERA)) {
            openLiveCamera()
        } else {
            cameraPermissionLauncher.launch(AppPermission.CAMERA.manifestPermissions.first())
        }
    }

    /** Opens the in-app camera, or the phone's camera app if it can't be used. */
    private fun openLiveCamera() {
        val config = captureConfig ?: runCatching { CaptureConfigLoader.load(requireContext().assets) }
            .onSuccess { captureConfig = it }
            .getOrNull()
        if (config == null) {
            fallBackToCameraApp()
            return
        }
        val controller = camera ?: LeafCameraController(requireContext().applicationContext, config, ServiceLocator.cornGate)
            .also { camera = it }
        val b = binding
        b.scanBoxOverlay.boxFraction = config.boxFraction
        b.scanBoxOverlay.boxCenterY = config.boxCenterY
        b.scanBoxOverlay.clear()
        b.scanCameraLegend.visibility = View.INVISIBLE
        b.scanCameraHint.setText(R.string.scan_camera_starting)
        autoCapture = AutoCapture(config.autoCaptureReadyChecks)
        b.scanCameraLayer.visibility = View.VISIBLE
        closeCameraOnBack.isEnabled = true
        // The preview's ViewPort exists only once it is laid out.
        b.scanPreview.post {
            if (_binding == null || b.scanCameraLayer.visibility != View.VISIBLE) return@post
            controller.start(
                previewView = b.scanPreview,
                owner = viewLifecycleOwner,
                onStatus = { renderCameraStatus(it) },
                onReady = {},
                onFailed = {
                    closeLiveCamera()
                    fallBackToCameraApp()
                },
            )
        }
    }

    private fun fallBackToCameraApp() {
        context?.let { Toast.makeText(it, R.string.scan_camera_fallback, Toast.LENGTH_LONG).show() }
        launchCamera()
    }

    private fun renderCameraStatus(status: LeafCameraController.Status) {
        val b = _binding ?: return
        if (b.scanCameraLayer.visibility != View.VISIBLE) return
        val decision = status.decision
        val auto = autoCapture ?: return
        val takeNow = auto.onCheck(decision)
        // Not corn = ignored: no shaded cells and no photo advice, only "looking for a corn leaf".
        // The quality grid appears once a corn leaf is in the box.
        if (decision.cornDetected) {
            b.scanBoxOverlay.show(status.quality.cells, ready = decision.canCapture && decision.hint == CaptureHint.READY)
        } else {
            b.scanBoxOverlay.clear()
        }
        b.scanCameraLegend.visibility = if (decision.cornDetected) View.VISIBLE else View.INVISIBLE
        b.scanCameraHint.setText(
            when (decision.hint) {
                CaptureHint.NOT_CORN -> R.string.scan_camera_not_corn
                CaptureHint.TOO_DARK -> R.string.scan_camera_too_dark
                CaptureHint.GLARE -> R.string.scan_camera_glare
                CaptureHint.HOLD_STILL -> R.string.scan_camera_hold_still
                CaptureHint.READY -> if (takeNow) R.string.scan_camera_capturing else R.string.scan_camera_ready
            }
        )
        b.scanCameraHint.setTextColor(
            if (decision.hint == CaptureHint.READY) ContextCompat.getColor(requireContext(), R.color.cg_accent_green)
            else 0xFFFFFFFF.toInt()
        )
        if (takeNow) takeLivePhoto()
    }

    private fun closeLiveCamera() {
        camera?.stop()
        val b = _binding ?: return
        b.scanCameraLayer.visibility = View.GONE
        b.scanBoxOverlay.clear()
        closeCameraOnBack.isEnabled = false
    }

    /**
     * Taken by itself once the leaf box is ready ([AutoCapture]): the photo, then the corn gate (a
     * non-corn photo is dropped and the camera keeps looking), then the GPS/farm check, then the model.
     */
    private fun takeLivePhoto() {
        val controller = camera ?: return
        val config = captureConfig ?: return
        controller.pause(true)
        val takenAt = System.currentTimeMillis()
        val dir = File(requireContext().cacheDir, "scan_capture").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "capture_$takenAt.jpg")
        // "Taking the photo…", not "Analyzing": it may still turn out not to be corn and be dropped.
        setProcessing(true, R.string.scan_camera_capturing)
        controller.takePhoto(
            file,
            onSaved = { saved -> onLivePhoto(saved, takenAt, config) },
            onFailed = {
                setProcessing(false)
                autoCapture?.reset()
                controller.pause(false)
                context?.let { ctx -> Toast.makeText(ctx, R.string.scan_camera_failed, Toast.LENGTH_SHORT).show() }
            },
        )
    }

    private fun onLivePhoto(file: File, takenAt: Long, config: CaptureConfig) {
        clearError()
        viewLifecycleOwner.lifecycleScope.launch {
            val photo = withContext(Dispatchers.IO) {
                runCatching { ScanImageDecoder.decode(requireContext().contentResolver, Uri.fromFile(file)) }.getOrNull()
            }
            if (photo == null) {
                closeLiveCamera()
                setProcessing(false)
                showError(getString(R.string.scan_invalid_image))
                return@launch
            }
            val leaf = withContext(Dispatchers.Default) { LeafCameraController.cropToBox(photo, config.boxFraction, config.boxCenterY) }
            // As in the live check: the whole photo AND the box must look like corn. The box alone is a
            // close-up, on which the gate takes other plants' leaves for corn (CornGate.checkAll).
            // Not corn = ignored: the photo is deleted and the camera keeps looking, with no error and
            // nothing analysed or saved. (A gate error is left to analyze(), which reports it.)
            val gate = ServiceLocator.cornGate
            val isCorn = gate == null || withContext(Dispatchers.Default) {
                runCatching { gate.checkAll(photo, leaf).isCorn }.getOrDefault(true)
            }
            if (!isCorn) {
                file.delete()
                resumeLiveCamera()
                return@launch
            }
            closeLiveCamera()
            setProcessing(false)
            val taken = resolveCapture(takenAt) ?: return@launch
            analyze(gateViews = emptyList(), leaf = leaf, taken = taken)
        }
    }

    /** Back to looking for a corn leaf after a dropped photo, if the camera is still open. */
    private fun resumeLiveCamera() {
        setProcessing(false)
        val b = _binding ?: return
        if (b.scanCameraLayer.visibility != View.VISIBLE) return
        b.scanBoxOverlay.clear()
        b.scanCameraLegend.visibility = View.INVISIBLE
        b.scanCameraHint.setText(R.string.scan_camera_not_corn)
        b.scanCameraHint.setTextColor(0xFFFFFFFF.toInt())
        autoCapture?.reset()
        camera?.pause(false)
    }

    private fun launchCamera() {
        val dir = File(requireContext().cacheDir, "scan_capture").apply { mkdirs() }
        val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(
            requireContext(),
            "${requireContext().packageName}.fileprovider",
            file
        )
        pendingCameraUri = uri
        takePictureLauncher.launch(uri)
    }

    /**
     * Signed in: the GPS fix is taken now, as the photo comes back from the camera; no fix = refused.
     * Then the photo is checked against the farmer's farms, and the frame step opens.
     */
    private fun handlePhotoTaken(uri: Uri, takenAt: Long) {
        clearError()
        viewLifecycleOwner.lifecycleScope.launch {
            val taken = resolveCapture(takenAt) ?: return@launch
            setProcessing(true)
            val bitmap = withContext(Dispatchers.IO) {
                runCatching { ScanImageDecoder.decode(requireContext().contentResolver, uri) }.getOrNull()
            }
            setProcessing(false)
            if (bitmap == null) {
                showError(getString(R.string.scan_invalid_image))
                return@launch
            }
            capture = taken
            showFrameStep(bitmap, taken)
        }
    }

    /**
     * When and where a photo was taken. Signed in: a fresh GPS fix (no fix = refused, error shown)
     * and the nearest farm. Guest: time only. Null = refused; the reason is already shown.
     */
    private suspend fun resolveCapture(takenAt: Long): Capture? {
        val user = ServiceLocator.authRepository.getCurrentUser()
            ?: return Capture(takenAt, position = null, accuracyM = null, farm = null, distanceM = null)
        setProcessing(true, R.string.scan_getting_location)
        val fix = runCatchingCancellable { ServiceLocator.locationHelper.getLastKnownLocation() }.getOrNull()
        if (fix == null) {
            setProcessing(false)
            showError(getString(R.string.scan_no_gps))
            return null
        }
        val position = GeoPoint(fix.latitude, fix.longitude)
        val nearest = ServiceLocator.farmRepository.nearestFarm(user.uid, position)
        setProcessing(false)
        if (nearest == null) {
            // Farms were removed while the camera was open.
            askToRecordFarm()
            return null
        }
        return Capture(
            takenAt = takenAt,
            position = position,
            accuracyM = if (fix.hasAccuracy()) fix.accuracy else null,
            farm = nearest.first.takeIf { nearest.second <= NEAR_FARM_M },
            nearestFarm = nearest.first,
            distanceM = nearest.second
        )
    }

    private fun showFrameStep(photo: Bitmap, taken: Capture) {
        framingPhoto = photo
        binding.scanFrameView.setImage(photo)
        renderCaptureNotice(taken)
        binding.scanFrameStep.visibility = View.VISIBLE
        closeFrameStepOnBack.isEnabled = true
    }

    private fun renderCaptureNotice(taken: Capture) {
        val notice = binding.scanFrameNotice
        val position = taken.position
        if (position == null) {
            notice.visibility = View.VISIBLE
            notice.setText(R.string.scan_guest_notice)
            notice.setTextColor(ContextCompat.getColor(requireContext(), R.color.cg_text_secondary))
            return
        }
        val stamp = getString(
            R.string.scan_capture_stamp,
            TimeFormat.dateTime(taken.takenAt),
            String.format(Locale.US, "%.5f, %.5f", position.lat, position.lng)
        )
        val farm = taken.farm
        notice.visibility = View.VISIBLE
        notice.text = if (farm != null) {
            getString(R.string.scan_capture_at_farm, farm.farmNameOrLabel, stamp)
        } else {
            getString(
                R.string.scan_capture_outside_farm,
                taken.distanceM?.toInt() ?: 0,
                taken.nearestFarm?.farmNameOrLabel.orEmpty(),
                stamp
            )
        }
        notice.setTextColor(
            ContextCompat.getColor(requireContext(), if (farm != null) R.color.cg_accent_green else R.color.cg_warning)
        )
    }

    private fun hideFrameStep() {
        framingPhoto = null
        capture = null
        binding.scanFrameView.clear()
        binding.scanFrameStep.visibility = View.GONE
        closeFrameStepOnBack.isEnabled = false
    }

    private fun onAnalyzeFramed() {
        val photo = framingPhoto ?: return
        val taken = capture ?: return
        val leaf = binding.scanFrameView.cropToFrame() ?: return
        // Fallback path (phone's camera app): the gate checks the whole photo, as it was trained.
        analyze(gateViews = listOf(photo), leaf = leaf, taken = taken)
    }

    /**
     * [gateViews]: what the corn gate checks; every view must pass ([checkAll]). Empty = already
     * checked (the in-app camera gates before closing, so non-corn photos never get here).
     */
    private fun analyze(gateViews: List<Bitmap>, leaf: Bitmap, taken: Capture) {
        clearError()
        setProcessing(true)
        viewLifecycleOwner.lifecycleScope.launch {
            // Corn gate first: a photo that isn't a corn leaf never reaches the disease classifier,
            // is never saved to history, and never opens the result sheet.
            val outcome = withContext(Dispatchers.Default) {
                runCatching {
                    val gate = gateViews.takeIf { it.isNotEmpty() }
                        ?.let { views -> ServiceLocator.cornGate?.checkAll(*views.toTypedArray()) }
                    if (gate != null && !gate.isCorn) {
                        ScanOutcome.NotCorn(gate)
                    } else {
                        ScanOutcome.Detected(ServiceLocator.cornLeafClassifier.classify(leaf))
                    }
                }
            }
            setProcessing(false)
            hideFrameStep()

            outcome.onSuccess { result ->
                when (result) {
                    is ScanOutcome.NotCorn -> showError(
                        getString(R.string.scan_not_corn, (result.gate.cornProbability * 100).toInt())
                    )
                    // The saved image is the crop, so history shows what was actually analysed.
                    is ScanOutcome.Detected -> onDetectionSuccess(leaf, result.detection, taken)
                }
            }
            outcome.onFailure { error ->
                showError(
                    when (error) {
                        is ModelNotReadyException -> getString(R.string.scan_model_not_ready)
                        is IllegalArgumentException -> getString(R.string.scan_invalid_image)
                        else -> error.message ?: getString(R.string.scan_invalid_image)
                    }
                )
            }
        }
    }

    private fun onDetectionSuccess(bitmap: Bitmap, result: DetectionResult, taken: Capture) {
        val owner = ServiceLocator.authRepository.getCurrentUser()?.uid
        viewLifecycleOwner.lifecycleScope.launch {
            if (owner == null || taken.position == null) {
                // Guest: show the result, keep nothing.
                val previewPath = withContext(Dispatchers.IO) { persistPreviewImage(bitmap) }
                ResultBottomSheet.newPreview(
                    diseaseCode = result.diseaseCode,
                    displayLabel = result.displayLabel,
                    confidence = result.confidence,
                    imagePath = previewPath,
                    capturedAt = taken.takenAt,
                    modelVersion = result.modelVersion
                ).show(childFragmentManager, ResultBottomSheet.TAG)
                return@launch
            }

            val imagePath = withContext(Dispatchers.IO) { persistImage(bitmap) }
            val farm = taken.farm
            // At a farm: filed under the farm's barangay. Away from every farm: the barangay the GPS
            // point lies in (for the farmer's own History only; it's never shared).
            val barangay = if (farm != null) {
                ServiceLocator.barangayResolver.find(farm.barangay, farm.municipality)
            } else {
                withContext(Dispatchers.Default) {
                    ServiceLocator.barangayResolver.resolve(taken.position.lat, taken.position.lng)
                }
            }
            val record = DiagnosisRecordEntity(
                userId = owner,
                farmId = farm?.farmId,
                diseaseCode = result.diseaseCode,
                displayLabel = result.displayLabel,
                confidence = result.confidence,
                imageUriOrLocalPath = imagePath,
                capturedAt = taken.takenAt,
                latitude = taken.position.lat,
                longitude = taken.position.lng,
                barangay = barangay?.name ?: farm?.barangay,
                municipality = barangay?.municipality ?: farm?.municipality,
                province = barangay?.province ?: farm?.province,
                modelVersion = result.modelVersion,
                outsideFarm = farm == null
            )
            val localId = ServiceLocator.diagnosisHistoryRepository.saveScan(record)
            ResultBottomSheet.newInstance(localId).show(childFragmentManager, ResultBottomSheet.TAG)
        }
    }

    private fun persistImage(bitmap: Bitmap): String {
        val dir = File(requireContext().filesDir, "scans").apply { mkdirs() }
        val file = File(dir, "scan_${System.currentTimeMillis()}.jpg")
        file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out) }
        return file.absolutePath
    }

    /** A guest's crop, for the result sheet only: one file in the cache, overwritten each time. */
    private fun persistPreviewImage(bitmap: Bitmap): String {
        val dir = File(requireContext().cacheDir, "scan_preview").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        // A new name each time, so the sheet's image loader doesn't show the previous guest scan.
        val file = File(dir, "preview_${System.currentTimeMillis()}.jpg")
        file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out) }
        return file.absolutePath
    }

    private fun setProcessing(processing: Boolean, messageRes: Int = R.string.scan_processing) {
        val b = _binding ?: return
        b.scanProcessingText.setText(messageRes)
        b.scanProcessingOverlay.visibility = if (processing) View.VISIBLE else View.GONE
        b.scanCameraButton.isEnabled = !processing
        b.scanFrameAnalyzeButton.isEnabled = !processing
        b.scanFrameRetakeButton.isEnabled = !processing
    }

    private fun showError(message: String) {
        val b = _binding ?: return
        b.scanError.visibility = View.VISIBLE
        b.scanError.text = message
    }

    private fun clearError() {
        _binding?.scanError?.visibility = View.GONE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        camera?.release()
        camera = null
        framingPhoto = null
        capture = null
        _binding = null
    }

    /** When and where a photo was taken. [position] null = guest scan (no location needed, nothing saved). */
    private data class Capture(
        val takenAt: Long,
        val position: GeoPoint?,
        val accuracyM: Float?,
        /** The farm it was taken at (within [NEAR_FARM_M]); null = away from every farm. */
        val farm: Farm?,
        val distanceM: Double?,
        val nearestFarm: Farm? = farm,
    )

    private sealed interface ScanOutcome {
        data class NotCorn(val gate: CornGateResult) : ScanOutcome
        data class Detected(val detection: DetectionResult) : ScanOutcome
    }

    companion object {
        /**
         * How far outside a farm's walked boundary a photo still counts as taken at that farm, in
         * metres. Corn fields aren't always walkable, so the farmer can scan from the edge or a path.
         */
        const val NEAR_FARM_M = 100.0
    }
}
