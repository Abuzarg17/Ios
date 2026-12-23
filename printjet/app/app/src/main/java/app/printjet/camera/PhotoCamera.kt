package app.printjet.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Log
import android.util.Rational
import android.util.Size
import android.view.Surface
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.printjet.qr.Focus
import app.printjet.qr.displayTurn
import app.printjet.scan.Corners
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.suspendCancellableCoroutine

/** The camera while it is open. */
interface OpenCamera {
    val hasFlash: Boolean
    val leastZoom: Float
    val mostZoom: Float

    /** Takes a photo of what the live picture shows into [to], upright by its EXIF; [onShutter] at the moment itself. Throws if that fails. */
    suspend fun take(to: File, onShutter: () -> Unit)
}

/** The live camera that takes photos. An interface, so that the screen can be tested without a camera. */
interface PhotoCamera {

    /** The picture's width to its height, as the phone is held now. */
    @Composable
    fun shape(): Float

    /**
     * The camera's picture. The [modifier] gives it the [shape]; its size may change at any time,
     * also while a photo is taken. While [looking], [onSeen] gets the paper in each picture that
     * was looked at, from 0 to 1 of the picture, or null.
     * [onOpen] gets the camera when it is ready, and null when it isn't any more; [onProblem] a
     * sentence when it can't be used, and null when it can again. All on the main thread.
     */
    @Composable
    fun Picture(
        looking: Boolean, zoom: Float, flash: Flash, focus: Focus?,
        onOpen: (OpenCamera?) -> Unit, onProblem: (String?) -> Unit, onSeen: (Corners?) -> Unit, modifier: Modifier
    )
}

/** The phone's camera at the back, or the only one it has. */
object PhonePhotos : PhotoCamera {

    /** Whether the picture is higher than wide, as the phone is held now. */
    @Composable
    private fun isUpright(): Boolean {
        val context = LocalContext.current
        val sensor = remember { sensorTurn(context) }
        return (sensor - degrees(displayTurn(context))).mod(180) == 90
    }

    @Composable
    override fun shape() = if (isUpright()) 3 / 4f else 4 / 3f

    @Composable
    override fun Picture(
        looking: Boolean, zoom: Float, flash: Flash, focus: Focus?,
        onOpen: (OpenCamera?) -> Unit, onProblem: (String?) -> Unit, onSeen: (Corners?) -> Unit, modifier: Modifier
    ) {
        val context = LocalContext.current
        val owner = LocalLifecycleOwner.current
        val isLooking by rememberUpdatedState(looking)
        val tellOpen by rememberUpdatedState(onOpen)
        val tellProblem by rememberUpdatedState(onProblem)
        val tellSeen by rememberUpdatedState(onSeen)
        val turn = displayTurn(context)
        val upright = isUpright()
        var open by remember { mutableStateOf<Open?>(null) }
        // A TextureView: what is drawn over it stays over it.
        val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }

        // Not with the picture's size on the screen: opening the camera again would cost the photo that is being taken.
        LaunchedEffect(owner, upright, turn) {
            val thread = Executors.newSingleThreadExecutor()
            val main = ContextCompat.getMainExecutor(context)
            // The whole picture of the sensor, for all three: what is seen is what is taken.
            val whole = AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO)
            val preview = Preview.Builder().setTargetRotation(turn).setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(whole).build()).build()
            val analysis = ImageAnalysis.Builder().setTargetRotation(turn)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                // One at a time: what comes meanwhile is left out.
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(
                    ResolutionSelector.Builder().setAspectRatioStrategy(whole)
                        .setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
                ).build()
            val capture = ImageCapture.Builder().setTargetRotation(turn)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setJpegQuality(95)
                .setResolutionSelector(
                    ResolutionSelector.Builder().setAspectRatioStrategy(whole).setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build()
                ).build()
            analysis.setAnalyzer(thread) { image ->
                val from = System.nanoTime()
                val looked = image.use {
                    if (!isLooking) return@use null
                    try {
                        val plane = it.planes[0]
                        Result.success(LiveFrame.of(plane.buffer, plane.rowStride, it.cropRect, it.imageInfo.rotationDegrees).paper())
                    } catch (e: OutOfMemoryError) {
                        null
                    }
                }
                if (looked != null) main.execute { if (isLooking) tellSeen(looked.getOrNull()) }
                // Ten a second are enough; the phone stays cooler.
                val rest = 100 - (System.nanoTime() - from) / 1_000_000
                if (looked != null && rest > 0) runCatching { Thread.sleep(rest) }
            }
            var provider: ProcessCameraProvider? = null
            var bound: Camera? = null
            val states = Observer<CameraState> { s ->
                if (s.error != null) tellProblem(PROBLEM) else if (s.type == CameraState.Type.OPEN) tellProblem(null)
            }
            try {
                provider = ProcessCameraProvider.awaitInstance(context)
                preview.surfaceProvider = view.surfaceProvider
                val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(analysis).addUseCase(capture)
                    .setViewPort(ViewPort.Builder(if (upright) Rational(3, 4) else Rational(4, 3), turn).build())
                    .build()
                val which = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                bound = provider.bindToLifecycle(owner, which, group)
                bound.cameraInfo.cameraState.observe(owner, states)
                open = Open(context, bound, capture).also { tellOpen(it) }
                awaitCancellation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "camera not opened", e)
                tellProblem(PROBLEM)
            } finally {
                bound?.cameraInfo?.cameraState?.removeObserver(states)
                open = null
                tellOpen(null)
                provider?.unbind(preview, analysis, capture)
                analysis.clearAnalyzer()
                thread.shutdownNow()
            }
        }
        val now = open
        LaunchedEffect(now, zoom) { now?.let { it.camera.cameraControl.setZoomRatio(zoom.coerceIn(it.leastZoom, it.mostZoom)) } }
        LaunchedEffect(now, flash) { now?.light(flash) }
        LaunchedEffect(focus) {
            // CameraX goes back to its own focus after 5 seconds.
            if (focus != null) open?.camera?.cameraControl?.startFocusAndMetering(
                FocusMeteringAction.Builder(view.meteringPointFactory.createPoint(focus.at.x, focus.at.y)).build()
            )
        }

        AndroidView({ view }, modifier)
    }

    private class Open(private val context: Context, val camera: Camera, private val capture: ImageCapture) : OpenCamera {
        override val hasFlash = camera.cameraInfo.hasFlashUnit()
        override val leastZoom get() = camera.cameraInfo.zoomState.value?.minZoomRatio ?: 1f
        override val mostZoom get() = camera.cameraInfo.zoomState.value?.maxZoomRatio ?: 1f

        /** On is a light that stays, so the user sees where it shines back from the paper. */
        fun light(flash: Flash) {
            if (!hasFlash) return
            capture.flashMode = if (flash == Flash.AUTO) ImageCapture.FLASH_MODE_AUTO else ImageCapture.FLASH_MODE_OFF
            camera.cameraControl.enableTorch(flash == Flash.ON)
        }

        override suspend fun take(to: File, onShutter: () -> Unit) = suspendCancellableCoroutine { done ->
            capture.takePicture(ImageCapture.OutputFileOptions.Builder(to).build(), ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
                override fun onCaptureStarted() = onShutter()
                override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                    if (done.isActive) done.resume(Unit) else to.delete()
                }
                override fun onError(e: ImageCaptureException) {
                    if (done.isActive) done.resumeWithException(e)
                }
            })
        }
    }

    private fun degrees(turn: Int) = when (turn) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    /** How the back camera's sensor sits in the phone: nearly always a quarter turn. */
    private fun sensorTurn(context: Context): Int = runCatching {
        val cameras = context.getSystemService(CameraManager::class.java)
        val all = cameras.cameraIdList.map { cameras.getCameraCharacteristics(it) }
        (all.firstOrNull { it[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK } ?: all.first())[CameraCharacteristics.SENSOR_ORIENTATION]
    }.getOrNull() ?: 90

    private const val PROBLEM = "The camera can't be used now. Close other apps that use it, then try again."
}
