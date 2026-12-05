package com.cornguard.app.ui.scan

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.cornguard.app.model.CornGate
import com.cornguard.app.model.checkAll
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Reads `assets/capture_config.json` (development values; see [CaptureConfig]). */
object CaptureConfigLoader {
    const val ASSET = "capture_config.json"

    fun load(assets: AssetManager): CaptureConfig {
        val json = JSONObject(assets.open(ASSET).bufferedReader().use { it.readText() })
        return CaptureConfig(
            analysesPerSecond = json.getInt("analyses_per_second"),
            boxFraction = json.getDouble("box_fraction").toFloat(),
            boxCenterY = json.getDouble("box_center_y").toFloat(),
            grid = json.getInt("grid"),
            sampleSize = json.getInt("sample_size"),
            minSharpness = json.getDouble("min_sharpness"),
            maxMotion = json.getDouble("max_motion"),
            minBrightness = json.getDouble("min_brightness"),
            maxBrightness = json.getDouble("max_brightness"),
            cellDarkBelow = json.getDouble("cell_dark_below"),
            glarePixelLevel = json.getInt("glare_pixel_level"),
            maxGlareFraction = json.getDouble("max_glare_fraction"),
            cellGlareFraction = json.getDouble("cell_glare_fraction"),
            requireCornToCapture = json.getBoolean("require_corn_to_capture"),
            autoCaptureReadyChecks = json.getInt("auto_capture_ready_checks"),
        )
    }
}

/**
 * The in-app scan camera (CameraX): live preview, the live check of the leaf box a few times a
 * second, and the photo. Offline only.
 *
 * Preview, analysis and capture are bound in one [UseCaseGroup] with the preview's ViewPort, so all
 * three describe the same visible area; the leaf box is defined on that area ([LeafBox]), which is
 * why the box drawn on screen, the box checked live and the box cut from the photo match.
 *
 * Live check per frame (at most [CaptureConfig.analysesPerSecond]): crop to the visible area, turn
 * upright, cut the box, run [LeafQuality] on the box and the [CornGate] on both the whole view and
 * the box (both must pass, see [checkAll]), then report on the main
 * thread. Frames arriving faster are dropped (STRATEGY_KEEP_ONLY_LATEST + a time check).
 */
class LeafCameraController(
    private val context: Context,
    private val config: CaptureConfig,
    private val gate: CornGate?,
) {
    /** One live check's result, delivered on the main thread. */
    data class Status(val quality: QualityReport, val decision: CaptureDecision.Decision, val cornProbability: Float?)

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val quality = LeafQuality(config)
    private val paused = AtomicBoolean(false)
    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var lastAnalysisAt = 0L

    /**
     * Opens the back camera into [previewView]. [onReady] fires once bound; [onFailed] if there is no
     * usable camera (the caller then falls back to the phone's camera app).
     */
    fun start(
        previewView: PreviewView,
        owner: LifecycleOwner,
        onStatus: (Status) -> Unit,
        onReady: () -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        quality.reset()
        paused.set(false)
        val main = ContextCompat.getMainExecutor(context)
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                val cameraProvider = future.get()
                provider = cameraProvider
                val viewPort = previewView.viewPort ?: error("preview not laid out yet")
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(ANALYSIS_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                            )
                            .build()
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                    .also { it.setAnalyzer(analysisExecutor) { image -> analyse(image, main, onStatus) } }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                imageCapture = capture
                val group = UseCaseGroup.Builder()
                    .setViewPort(viewPort)
                    .addUseCase(preview)
                    .addUseCase(analysis)
                    .addUseCase(capture)
                    .build()
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group)
            }.onSuccess { onReady() }.onFailure { error ->
                Log.w(TAG, "Couldn't open the in-app camera", error)
                stop()
                onFailed(error)
            }
        }, main)
    }

    /** Stops the live check without closing the camera (while a photo is being analysed). */
    fun pause(value: Boolean) {
        paused.set(value)
        if (!value) quality.reset()
    }

    /** Takes the photo into [file] (JPEG cropped to the visible area, EXIF-rotated). */
    fun takePhoto(file: File, onSaved: (File) -> Unit, onFailed: (Throwable) -> Unit) {
        val capture = imageCapture ?: return onFailed(IllegalStateException("camera not open"))
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) = onSaved(file)
                override fun onError(exception: ImageCaptureException) = onFailed(exception)
            }
        )
    }

    fun stop() {
        paused.set(true)
        runCatching { provider?.unbindAll() }
        imageCapture = null
    }

    /** Call once, when the screen is destroyed. */
    fun release() {
        stop()
        analysisExecutor.shutdown()
    }

    private fun analyse(image: ImageProxy, main: java.util.concurrent.Executor, onStatus: (Status) -> Unit) {
        image.use { proxy ->
            val now = SystemClock.elapsedRealtime()
            if (paused.get() || now - lastAnalysisAt < 1000L / config.analysesPerSecond) return
            lastAnalysisAt = now
            val view = runCatching { uprightViewOf(proxy) }.getOrElse { Log.w(TAG, "live check failed", it); return }
            val box = cropToBox(view, config.boxFraction, config.boxCenterY)
            val sample = Bitmap.createScaledBitmap(box, config.sampleSize, config.sampleSize, true)
            val pixels = IntArray(config.sampleSize * config.sampleSize)
            sample.getPixels(pixels, 0, config.sampleSize, 0, 0, config.sampleSize, config.sampleSize)
            val report = quality.analyse(pixels, config.sampleSize)
            // Both the whole view and the box must look like corn: the box alone is a close-up, on
            // which the gate takes other plants' leaves for corn ([checkAll]).
            val gateResult = gate?.let { g -> runCatching { g.checkAll(view, box) }.getOrNull() }
            val decision = CaptureDecision.decide(
                report, gateResult?.cornProbability, gateResult?.threshold ?: DEFAULT_CORN_THRESHOLD, config
            )
            if (!paused.get()) main.execute { onStatus(Status(report, decision, gateResult?.cornProbability)) }
        }
    }

    /** One analysis frame as the farmer sees it: visible area only, upright. */
    private fun uprightViewOf(proxy: ImageProxy): Bitmap {
        val full = proxy.toBitmap()
        val crop = proxy.cropRect
        val visible = Bitmap.createBitmap(full, crop.left, crop.top, crop.width(), crop.height())
        return if (proxy.imageInfo.rotationDegrees == 0) visible else Bitmap.createBitmap(
            visible, 0, 0, visible.width, visible.height,
            Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()) }, true
        )
    }

    companion object {
        private const val TAG = "LeafCamera"
        private val ANALYSIS_SIZE = Size(640, 480)
        /** Only used if a gate result is missing; the gate's own threshold comes from its config. */
        private const val DEFAULT_CORN_THRESHOLD = 0.5f

        /** Cuts the leaf box out of a captured photo that is already upright and cropped to the visible area. */
        fun cropToBox(photo: Bitmap, fraction: Float, centerY: Float): Bitmap {
            val b = LeafBox.boxIn(photo.width, photo.height, fraction, centerY)
            return Bitmap.createBitmap(photo, b.left, b.top, b.width, b.height)
        }
    }
}
