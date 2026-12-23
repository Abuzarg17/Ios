package app.printjet.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.fit
import app.printjet.scan.ScanImaging
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Small pictures of documents for lists: the first page of a PDF, or the picture itself. Made one
 * at a time and kept beside the document, so each is drawn once and then only loaded.
 */
class DocThumbs private constructor(private val library: Library) {

    private val one = Mutex()
    private val kept = object : LruCache<String, Bitmap>(MOST_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** Those there is no picture of: a password, a damaged file. Not tried again while the app runs. */
    private val without: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun key(doc: Doc) = "${doc.id} ${doc.changed}"

    /** The picture if it is in memory: a list that comes back shows it at once. */
    fun ready(doc: Doc): Bitmap? = if (has(doc)) kept[key(doc)] else null

    /** Whether a document of this kind has a picture. A locked one shows none. */
    fun has(doc: Doc): Boolean = !doc.isFolder && doc.lock == null && (doc.kind == Kind.PDF || doc.kind == Kind.PICTURE)

    suspend fun of(doc: Doc): Bitmap? {
        if (!has(doc)) return null
        val key = key(doc)
        kept[key]?.let { return it }
        if (key in without) return null
        return withContext(Dispatchers.IO) {
            val file = File(library.side(doc), NAME)
            (kept[key] ?: file.takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) } ?: one.withLock { kept[key] ?: made(doc) })
                ?.also { kept.put(key, it) } ?: null.also { without += key }
        }
    }

    private suspend fun made(doc: Doc): Bitmap? = try {
        val file = library.fileOf(doc)
        val picture = if (doc.kind == Kind.PDF) PdfPictures.use(file) { it.fit(0, EDGE) } else ScanImaging.decodeUpright(file, EDGE)
        if (picture != null) library.beside(doc) { side ->
            val part = File(side, "$NAME.part")
            // It says so, and throws nothing, when the phone is full: half a picture isn't kept.
            if (part.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 85, it) }) part.renameTo(File(side, NAME)) else part.delete()
        }
        picture
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    companion object {
        private const val NAME = "thumb.jpg"

        /** Long edge in pixels: a tile on a phone with a very fine screen. */
        private const val EDGE = 480
        private const val MOST_BYTES = 24 * 1024 * 1024

        @Volatile
        private var one: DocThumbs? = null

        fun of(library: Library): DocThumbs = one?.takeIf { it.library === library } ?: synchronized(this) {
            one?.takeIf { it.library === library } ?: DocThumbs(library).also { one = it }
        }
    }
}
