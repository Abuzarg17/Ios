package app.printjet.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.printjet.camera.CameraMode
import app.printjet.files.Kind
import app.printjet.pdftools.PdfStamp
import app.printjet.pdftools.PdfToolsModel
import app.printjet.pdftools.Signature
import app.printjet.scan.ScanFiles
import app.printjet.scan.ScanImaging
import app.printjet.sign.SignatureModel
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The list of saved signatures over the Sign tool or in Settings, and what it opens outside PrintJet. */
@Stable
internal class Pen(
    val model: SignatureModel,
    /** Starts making one: the camera, the gallery and the files come first where they are needed. */
    val start: (Maker) -> Unit,
    /** As a PNG, to a place the user chooses. */
    val export: (Signature) -> Unit,
    private val onShut: () -> Unit
) {
    val choosing: Boolean get() = model.listed

    fun open() {
        model.listOpened()
        model.listed = true
    }

    /** Whatever was being opened for a new one ends too. */
    fun shut() {
        onShut()
        model.listOpened()
        model.close()
    }
}

/** [closes]: what is being made goes when the screen does; otherwise whoever shows it closes the [model]. */
@Composable
internal fun rememberPen(model: SignatureModel, closes: Boolean = true): Pen {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Which of the two was opened; the picture may come after Android restarted PrintJet.
    var from by rememberSaveable { mutableStateOf(Maker.CAMERA) }
    // A picture from the cloud can come after the list was closed: then it isn't wanted any more.
    var waiting by rememberSaveable { mutableStateOf(false) }
    val pictures = rememberPictures(
        { if (waiting) model.message = it }, mode = CameraMode.SIGNATURE,
        // It lies over PrintJet's own screen, so what it brings is wanted. It has a gallery of its own.
        onShots = { shots -> waiting = false; model.picture(shots.single().file, search = !shots.single().chosen && model.auto) }
    ) { files ->
        if (waiting) model.picture(files.single(), search = from == Maker.CAMERA && model.auto) else files.single().delete()
        waiting = false
    }
    val document = rememberFilePicker(setOf(Kind.PDF, Kind.PICTURE)) { model.document(it.single()) }

    var file by rememberSaveable { mutableStateOf("") }
    var color by rememberSaveable { mutableIntStateOf(0) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri: Uri? ->
        if (uri != null) scope.launch(Dispatchers.Main.immediate) {
            try {
                withContext(Dispatchers.IO) { writePng(context, File(file), color, uri) }
                Toast.makeText(context, "Signature saved as a picture", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "signature not exported: ${e.javaClass.simpleName}")
                model.message = "The picture couldn't be saved there. Choose another place."
            }
        }
    }
    val pen = remember(model) {
        Pen(model, start = { m ->
            when (m) {
                Maker.DRAW -> model.draw()
                Maker.TYPE -> model.type()
                Maker.GALLERY -> { from = m; waiting = true; pictures.gallery() }
                Maker.CAMERA -> { from = m; waiting = true; pictures.camera() }
                Maker.DOCUMENT -> document()
            }
        }, export = { s -> file = s.file.path; color = s.color; save.launch("Signature.png") }, onShut = { waiting = false })
    }
    DisposableEffect(pen) {
        // Left for something else, not only turned: what was being made goes.
        onDispose { if (closes && context.findActivity()?.isChangingConfigurations != true) model.close() }
    }
    return pen
}

/** Writes the signature [ink] in [color] to [to]; no copy stays in PrintJet. */
private fun writePng(context: Context, ink: File, color: Int, to: Uri) {
    val f = File.createTempFile("signature", ".png", ScanImaging.sharedDir(context))
    try {
        val b = PdfStamp.tinted(Signature(ink, color, 1, 1), color)
        FileOutputStream(f).use { check(b.compress(Bitmap.CompressFormat.PNG, 100, it)) { "not written" } }
        ScanFiles.copyTo(context, f, to, paper = false)
    } finally {
        f.delete()
    }
}

/** Shows the page that makes a signature (then it returns true) or the sheet of saved ones. [say] gets a problem when neither shows. */
@Composable
internal fun Pen.makerShown(say: (String) -> Unit): Boolean {
    val making = model.making
    if (making != null) {
        SignatureMaker(model, making)
        return true
    }
    if (choosing) PrintJetSheet(::shut) {
        SignatureList(model, onUse = { model.chosen = it; model.picked = it; shut() }, onExport = export, onNew = start)
    } else model.message?.let {
        LaunchedEffect(it) {
            say(it)
            model.message = null
        }
    }
    return false
}

/** Leaving the Sign tool with signatures that aren't in any file yet: asks first. */
@Composable
internal fun askingToLeave(model: PdfToolsModel, host: ToolHost): ToolHost {
    var asking by remember { mutableStateOf(false) }
    val back: () -> Unit = { if (model.unsaved) asking = true else host.back() }
    BackHandler { back() }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Leave without saving?") },
        text = { Text("The document stays as it was, without the signatures you placed.") },
        confirmButton = { TextButton(onClick = { asking = false; host.back() }) { Text("Leave") } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Stay") } }
    )
    return host.with(back)
}
