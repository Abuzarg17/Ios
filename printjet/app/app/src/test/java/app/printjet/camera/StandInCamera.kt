package app.printjet.camera

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import app.printjet.MadeUpPhotos
import app.printjet.qr.Focus
import app.printjet.scan.Corners
import app.printjet.scan.PaperFinder
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/** Stands in for the phone's camera: shows a drawn picture, finds the paper in it as the real one does, and "takes" it. */
class StandInCamera(first: Bitmap, private val width: Float = 3 / 4f) : PhotoCamera, OpenCamera {
    var scene by mutableStateOf(first)
        private set
    private var paper: Corners? = look(first)
    var flash: Flash? = null
    var zoom = 0f
    var looks = false
    var taken = 0
    var isOpen = false
    /** The camera is used by another app. */
    var broken by mutableStateOf(false)
    /** It didn't open, and doesn't notice by itself that it could now. */
    var stuck = false
    /** Taking a photo fails. */
    var fails = false
    /** A photo is too big for the phone's memory. */
    var huge = false
    /** A photo takes until this is complete. */
    var wait: CompletableDeferred<Unit>? = null
    override var hasFlash = true
    override val leastZoom = 0.6f
    override val mostZoom = 8f

    fun show(picture: Bitmap) {
        paper = look(picture)
        scene = picture
    }

    private fun look(b: Bitmap): Corners? {
        val small = Bitmap.createScaledBitmap(b, b.width * LiveFrame.EDGE / maxOf(b.width, b.height), b.height * LiveFrame.EDGE / maxOf(b.width, b.height), true)
        return PaperFinder.find(small)?.let { c -> Corners.of(c.all.map { Offset(it.x / small.width, it.y / small.height) }) }
    }

    @Composable
    override fun shape() = width

    @Composable
    override fun Picture(
        looking: Boolean, zoom: Float, flash: Flash, focus: Focus?,
        onOpen: (OpenCamera?) -> Unit, onProblem: (String?) -> Unit, onSeen: (Corners?) -> Unit, modifier: Modifier
    ) {
        val isLooking by rememberUpdatedState(looking)
        val seen by rememberUpdatedState(onSeen)
        SideEffect { this.flash = flash; this.zoom = zoom; looks = looking }
        DisposableEffect(broken) {
            isOpen = !broken && !stuck
            if (!isOpen) onProblem("The camera can't be used now.") else { onProblem(null); onOpen(this@StandInCamera) }
            onDispose { isOpen = false; onOpen(null) }
        }
        LaunchedEffect(Unit) {
            while (true) {
                if (isLooking && !broken) seen(paper)
                delay(100)
            }
        }
        Image(scene.asImageBitmap(), "The live picture", modifier, contentScale = ContentScale.FillBounds)
    }

    override suspend fun take(to: File, onShutter: () -> Unit) {
        if (fails) error("no photo")
        if (huge) throw OutOfMemoryError("made up")
        onShutter()
        wait?.await()
        MadeUpPhotos.jpeg(scene, to)
        taken++
    }
}
