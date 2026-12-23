package app.printjet.qr

import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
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
import androidx.camera.core.ImageProxy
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation

/** A tap on the camera's picture, at [at] in it. Not equal to another tap on the same place. */
class Focus(val at: Offset)

/** The live camera that reads codes. An interface, so that the screen can be tested without a camera. */
interface CodeCamera {

    /**
     * The camera's picture, filling [size], and the codes in [frame] of it, while [reading].
     * The last tap, [focus], makes that place sharp and measures the light there. [onLight] says
     * whether there is a light that [torch] can turn on; [onProblem] a sentence when the camera
     * can't be used, and null when it can again. All are called on the main thread.
     */
    @Composable
    fun Picture(
        size: IntSize,
        frame: IntRect,
        reading: Boolean,
        torch: Boolean,
        focus: Focus?,
        onLight: (Boolean) -> Unit,
        onProblem: (String?) -> Unit,
        onCode: (Code) -> Unit,
        modifier: Modifier
    )
}

/** The phone's camera at the back, or the only one it has. */
object PhoneCamera : CodeCamera {

    @Composable
    override fun Picture(
        size: IntSize,
        frame: IntRect,
        reading: Boolean,
        torch: Boolean,
        focus: Focus?,
        onLight: (Boolean) -> Unit,
        onProblem: (String?) -> Unit,
        onCode: (Code) -> Unit,
        modifier: Modifier
    ) {
        val context = LocalContext.current
        val owner = LocalLifecycleOwner.current
        val isLit by rememberUpdatedState(torch)
        val isReading by rememberUpdatedState(reading)
        val tellLight by rememberUpdatedState(onLight)
        val tellProblem by rememberUpdatedState(onProblem)
        val tellCode by rememberUpdatedState(onCode)
        val turn = displayTurn(context)
        var camera by remember { mutableStateOf<Camera?>(null) }
        // A TextureView: it slides in with the screen, and what is drawn over it stays over it.
        val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }

        LaunchedEffect(owner, size, frame, turn) {
            val thread = Executors.newSingleThreadExecutor()
            val main = ContextCompat.getMainExecutor(context)
            val shape = selector(AspectRatioStrategy(AspectRatio.RATIO_16_9, AspectRatioStrategy.FALLBACK_RULE_AUTO))
            val preview = Preview.Builder().setTargetRotation(turn).setResolutionSelector(shape).build()
            val analysis = ImageAnalysis.Builder().setTargetRotation(turn).setResolutionSelector(shape).build()
            val reader = CodeReader()
            analysis.setAnalyzer(thread) { image ->
                val code = image.use {
                    if (!isReading) return@use null
                    try {
                        reader.glance(inFrame(it, size, frame))
                    } catch (e: OutOfMemoryError) {
                        Log.w("PrintJet", "camera picture not read", e)
                        null
                    }
                }
                if (code != null) main.execute { tellCode(code) }
            }
            var provider: ProcessCameraProvider? = null
            var bound: Camera? = null
            val states = Observer<CameraState> { s ->
                if (s.error != null) tellProblem(PROBLEM) else if (s.type == CameraState.Type.OPEN) tellProblem(null)
            }
            try {
                provider = ProcessCameraProvider.awaitInstance(context)
                preview.surfaceProvider = view.surfaceProvider
                val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(analysis)
                    // The same part of the camera's picture for both: what is seen is what is read.
                    .setViewPort(ViewPort.Builder(Rational(size.width, size.height), turn).build())
                    .build()
                val which = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                bound = provider.bindToLifecycle(owner, which, group).also {
                    camera = it
                    // Binding again, after a turn or a fold, puts the light out.
                    if (isLit) it.light(true)
                    tellLight(it.cameraInfo.hasFlashUnit())
                    it.cameraInfo.cameraState.observe(owner, states)
                }
                awaitCancellation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "camera not opened", e)
                tellProblem(PROBLEM)
            } finally {
                bound?.cameraInfo?.cameraState?.removeObserver(states)
                if (camera === bound) camera = null
                provider?.unbind(preview, analysis)
                analysis.clearAnalyzer()
                thread.shutdown()
            }
        }
        LaunchedEffect(camera, torch) { camera?.light(torch) }
        LaunchedEffect(focus) {
            // CameraX goes back to its own focus after 5 seconds.
            if (focus != null) camera?.cameraControl?.startFocusAndMetering(
                FocusMeteringAction.Builder(view.meteringPointFactory.createPoint(focus.at.x, focus.at.y)).build()
            )
        }

        AndroidView({ view }, modifier)
    }

    private fun Camera.light(on: Boolean) {
        if (cameraInfo.hasFlashUnit()) cameraControl.enableTorch(on)
    }

    private const val PROBLEM = "The camera can't be used now. Close other apps that use it, then try again."

    /** Large enough for the small squares of a full code inside the frame. */
    private fun selector(shape: AspectRatioStrategy) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(shape)
        .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
        .build()

    private fun inFrame(image: ImageProxy, size: IntSize, frame: IntRect): Grey {
        val plane = image.planes[0]
        return cut(plane.buffer, plane.rowStride, inPicture(frame, size, image.cropRect, image.imageInfo.rotationDegrees))
    }
}

/** How the display is turned. PrintJet's screen stays when the phone is turned or folded, so it has to be asked. */
@Composable
internal fun displayTurn(context: Context): Int {
    fun now() = runCatching { ContextCompat.getDisplayOrDefault(context).rotation }.getOrDefault(Surface.ROTATION_0)
    var turn by remember { mutableIntStateOf(now()) }
    DisposableEffect(context) {
        val displays = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) {}
            override fun onDisplayRemoved(id: Int) {}
            override fun onDisplayChanged(id: Int) { turn = now() }
        }
        displays.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { displays.unregisterDisplayListener(listener) }
    }
    return turn
}

/**
 * Where [frame], of a view of [size], lies in the camera's picture. The view shows [seen] of that
 * picture, turned to the right by [degrees].
 */
internal fun inPicture(frame: IntRect, size: IntSize, seen: Rect, degrees: Int): Rect {
    val left = frame.left.toFloat() / size.width
    val right = frame.right.toFloat() / size.width
    val top = frame.top.toFloat() / size.height
    val bottom = frame.bottom.toFloat() / size.height
    fun rect(l: Float, t: Float, r: Float, b: Float) = Rect(
        seen.left + (l * seen.width()).roundToInt(), seen.top + (t * seen.height()).roundToInt(),
        seen.left + (r * seen.width()).roundToInt(), seen.top + (b * seen.height()).roundToInt()
    ).apply { check(intersect(seen)) }
    return when (degrees) {
        90 -> rect(top, 1 - right, bottom, 1 - left)
        180 -> rect(1 - right, 1 - bottom, 1 - left, 1 - top)
        270 -> rect(1 - bottom, left, 1 - top, right)
        else -> rect(left, top, right, bottom)
    }
}

/** The points of [part] from the grey plane of a camera picture, whose rows are [stride] bytes apart. */
internal fun cut(plane: ByteBuffer, stride: Int, part: Rect): Grey {
    val out = ByteArray(part.width() * part.height())
    for (y in 0 until part.height()) {
        plane.position((part.top + y) * stride + part.left)
        plane.get(out, y * part.width(), part.width())
    }
    return Grey(out, part.width(), part.height())
}
