package app.printjet.qr

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.ToolModel
import app.printjet.scan.ScanImaging
import app.printjet.ui.Shortcut
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** QR codes and barcodes, read with the camera or from a picture. Nothing of them is kept. */
class QrModel(app: Application) : AndroidViewModel(app), ToolModel {

    private val _code = MutableStateFlow<String?>(null)
    /** What the code says that was read last, until [again]. While there is one, no other is read. */
    val code: StateFlow<String?> = _code

    private val _hits = MutableStateFlow(0)
    /** Counts the codes, for the haptic. */
    val hits: StateFlow<Int> = _hits

    private val _busy = MutableStateFlow(false)
    /** A picture is being read. */
    val busy: StateFlow<Boolean> = _busy

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _torch = MutableStateFlow(false)
    val torch: StateFlow<Boolean> = _torch

    private val _watching = MutableStateFlow(false)
    /** The camera's codes count: only while the tool is in front, see [watch]. */
    val watching: StateFlow<Boolean> = _watching

    private val folder = File(app.cacheDir, "codes")
    /** A copy that was left because Android closed PrintJet meanwhile. */
    private val cleared = viewModelScope.launch(Dispatchers.IO) { folder.deleteRecursively() }
    private var reading: Job? = null
    /** A bar code that was seen once. */
    private var unsure: String? = null

    /** The camera sees [code]. A bar code counts when two pictures in a row that have one say the same. */
    fun found(code: Code) {
        if (!_watching.value || _code.value != null || _busy.value) return
        if (code.sure || code.text == unsure) show(code) else unsure = code.text
    }

    private fun show(code: Code) {
        unsure = null
        _message.value = null
        _code.value = code.text
        _hits.value++
    }

    /**
     * Whether the tool is in front. [close] ends it too: the camera still sends something while the
     * screen slides away.
     */
    fun watch(on: Boolean) {
        _watching.value = on
    }

    /** Puts the code away; the camera reads again. */
    fun again() {
        _code.value = null
    }

    fun light(on: Boolean) {
        _torch.value = on
    }

    fun say(text: String?) {
        _message.value = text
    }

    /** Reads the first code in these pictures. */
    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        if (files.isEmpty()) return
        reading?.cancel()
        again()
        say(null)
        _busy.value = true
        reading = viewModelScope.launch {
            cleared.join()
            var problem: String? = null
            for (file in files) {
                val code = try {
                    withContext(Dispatchers.Default) { read(picture(file)) }
                } catch (e: OutOfMemoryError) {
                    Log.w("PrintJet", "picture too big", e)
                    problem = "This picture is too big for this phone. Choose a smaller one."
                    continue
                } catch (e: IOException) {
                    Log.w("PrintJet", "picture not read", e)
                    if (problem == null) problem = "This picture can't be read."
                    continue
                }
                if (code != null) {
                    _busy.value = false
                    show(code)
                    return@launch
                }
                problem = if (files.size == 1) "No code was found in this picture. Try a sharper one, or crop it to the code." else "No code was found in these pictures."
            }
            _busy.value = false
            say(problem)
        }
    }

    override fun close() {
        watch(false)
        reading?.cancel()
        _busy.value = false
        unsure = null
        again()
        say(null)
        light(false)
    }

    /** Decoded from a copy, which is needed for no longer than that. */
    private suspend fun picture(uri: Uri): Bitmap = withContext(Dispatchers.IO) {
        folder.mkdirs()
        val copy = File.createTempFile("code", null, folder)
        try {
            val from = try {
                getApplication<Application>().contentResolver.openInputStream(uri)
            } catch (e: SecurityException) {
                throw IOException(e)
            }
            (from ?: throw IOException("nothing there")).use { i -> FileOutputStream(copy).use { i.copyTo(it) } }
            ScanImaging.decodeUpright(copy, LARGEST) ?: throw IOException("not a picture")
        } finally {
            copy.delete()
        }
    }

    /**
     * Small first: it is quick, and a large blurred code is only found there. As with the camera, a
     * bar code is looked at twice.
     */
    private suspend fun read(picture: Bitmap): Code? {
        val large = try {
            Grey.of(picture, margin = maxOf(picture.width, picture.height) / 20 + 10)
        } finally {
            picture.recycle()
        }
        val sizes = generateSequence(large) { it.halved() }.takeWhile { it === large || maxOf(it.width, it.height) >= SMALLEST }.toList()
        val reader = CodeReader()
        var unsure: Code? = null
        for (size in sizes.asReversed()) {
            yield()
            val code = reader.read(size) ?: continue
            if (code.sure || code == unsure) return code
            unsure = code
        }
        return unsure
    }

    private companion object {
        /** The longest side a picture is read at: a small code in a big photo needs it large. */
        const val LARGEST = 3000

        /** Below this a picture has no use for being made smaller still. */
        const val SMALLEST = 400
    }
}
