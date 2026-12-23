package app.printjet.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.camera.Ask
import app.printjet.camera.CameraChoice
import app.printjet.camera.CameraMode
import app.printjet.camera.CameraModel
import app.printjet.camera.Shot
import app.printjet.docscan.DocScanModel
import app.printjet.scan.ScanFiles
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ways to get pictures into a tool. Each arrives as a file of PrintJet's own in the cache,
 * for the receiver to move or delete. Photos come from PrintJet's camera if that was chosen
 * ([CameraChoice]), otherwise from Google's scanner or the phone's camera app.
 */
@Stable
class Pictures internal constructor(
    /** One photo, as it is. */
    val camera: () -> Unit,
    /** From the phone's gallery. */
    val gallery: () -> Unit,
    /** Paper: its edges are found and it is straightened. */
    val scanner: () -> Unit,
    /** The next photo that belongs to the one just taken: PrintJet's camera opens again. With another camera the user asks for it. */
    val goOn: () -> Unit = {}
)

/** The tool in which something shows; null outside of the tools. */
val LocalTool = staticCompositionLocalOf<Tool?> { null }

/** Where the photos for [mode] in [tool] go: known before the tool's screen is there. */
internal fun door(mode: CameraMode, tool: Tool?) = "$mode/$tool"

/**
 * [limit] is how many pictures the gallery and the scanner may give; [say] tells the user about a
 * problem. [mode] is what PrintJet's camera opens in: paper or a photo as it is, if none is given.
 * Then it may bring [most] photos in a row, and [onShots] gets them, where the tool can use what the
 * camera knows about them.
 */
@Composable
fun rememberPictures(
    say: (String) -> Unit, limit: Int = 1, mode: CameraMode? = null, most: Int = limit, onShots: ((List<Shot>) -> Unit)? = null, onPictures: (List<File>) -> Unit
): Pictures {
    val context = LocalContext.current
    val own: CameraModel = viewModel()
    val tool = LocalTool.current
    val other = rememberSaveable { UUID.randomUUID().toString() }
    // The end of the name is the tool in both cases: see CameraModel.forget.
    val to = if (mode?.tool != null) door(mode, tool) else "$other/$tool"
    val hand by rememberUpdatedState(onShots ?: { shots -> onPictures(shots.map { it.file }) })
    LaunchedEffect(own.hasFor(to), to) { own.pickUp(to)?.let { if (it.isNotEmpty()) hand(it) } }
    val scope = rememberCoroutineScope()
    val tell by rememberUpdatedState(say)
    val deliver by rememberUpdatedState(onPictures)

    fun take(uris: List<Uri>) {
        scope.launch {
            val files = withContext(Dispatchers.IO) { uris.mapNotNull { copyIn(context, it) } }
            if (files.isNotEmpty()) deliver(files)
            // After that: whoever takes the pictures begins with a clean slate.
            val missing = uris.size - files.size
            if (missing > 0) tell(if (missing == 1) (if (uris.size == 1) "This picture can't be read." else "1 picture can't be read.") else "$missing pictures can't be read.")
        }
    }

    // One name for the photo being taken: Android may close PrintJet while the camera is open.
    val shot = remember { File(folder(context), "camera.jpg") }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        if (taken) take(listOf(Uri.fromFile(shot)))
    }
    fun shoot() = runCatching {
        shot.delete()
        photo.launch(ScanFiles.uriFor(context, shot))
    }.onFailure {
        Log.w("PrintJet", "camera not opened", it)
        tell("No camera app was found.")
    }

    // PrintJet's own QR scanner makes it ask for the camera, and then the camera app needs it too.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) shoot() else tell("PrintJet may not use the camera. Allow it in the phone's settings, under Apps.")
    }
    val pickOne = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let { uri -> take(listOf(uri)) } }
    val pickMany = rememberLauncherForActivityResult(remember(limit) { ActivityResultContracts.PickMultipleVisualMedia(limit.coerceAtLeast(2)) }) { if (it.isNotEmpty()) take(it) }

    var pending by remember { mutableStateOf<IntentSenderRequest?>(null) }
    // The scanner takes a moment to open: a second tap meanwhile doesn't bring a second one.
    var asked by remember { mutableStateOf(false) }
    val scan = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        asked = false
        if (r.resultCode == Activity.RESULT_OK) DocScanModel.resultPages(r.data).let { if (it.isNotEmpty()) take(it) }
    }
    LaunchedEffect(pending) {
        val request = pending ?: return@LaunchedEffect
        pending = null
        runCatching { scan.launch(request) }.onFailure { asked = false; tell("The document scanner couldn't open. Try again.") }
    }

    return remember(limit, most, to) {
        val isOwn = { CameraChoice.chosen(context) == CameraChoice.OWN }
        fun open(plain: CameraMode, limit: Int) = own.open(Ask(to, mode ?: plain, limit, tool))
        Pictures(
            camera = {
                if (isOwn()) open(CameraMode.PHOTO, 1)
                else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) shoot()
                else permission.launch(Manifest.permission.CAMERA)
            },
            gallery = {
                val pictures = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                if (limit > 1) pickMany.launch(pictures) else pickOne.launch(pictures)
            },
            scanner = {
                val activity = context.findActivity()
                if (isOwn()) open(CameraMode.PAPER, most)
                else if (activity == null) tell("The document scanner needs PrintJet in the foreground.")
                else if (!asked) {
                    asked = true
                    DocScanModel.startScanner(activity, { pending = it }, { asked = false; tell(it) }, limit)
                }
            },
            goOn = { if (isOwn()) open(CameraMode.PAPER, 1) }
        )
    }
}

private fun folder(context: Context) = File(context.cacheDir, "pictures").apply { mkdirs() }

private fun copyIn(context: Context, uri: Uri): File? {
    val to = File.createTempFile("picture", ".jpg", folder(context))
    return runCatching {
        val input = context.contentResolver.openInputStream(uri) ?: error("unreadable")
        input.use { i -> FileOutputStream(to).use { o -> i.copyTo(o) } }
        // The camera's or the scanner's own copy, in PrintJet's cache, isn't needed any more.
        if (uri.scheme == "file") uri.path?.let { File(it) }
            ?.takeIf { it.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator) }
            ?.delete()
        to
    }.onFailure {
        Log.w("PrintJet", "picture not copied", it)
        to.delete()
    }.getOrNull()
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
