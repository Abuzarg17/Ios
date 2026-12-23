package app.printjet.zip

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.EncryptionMethod

/** A file to pack, and its place in the archive: "Bills/March.pdf". A place that ends in "/" is an empty folder. */
class Packed(val path: String, val file: File)

/** Packs files into a ZIP, with a password if wanted. */
object Zipper {

    /** Writes [out]. Can be cancelled. Throws a sentence for the user; then nothing is left. */
    suspend fun pack(files: List<Packed>, out: File, password: String? = null, onProgress: (Float) -> Unit = {}): Unit =
        packWaiting(files, out, password) { onProgress(it) }

    /** As [pack]; the work waits while [onProgress] does, and [now] says where a file is once its turn comes. A name that is there already gets "_1", "_2"… */
    internal suspend fun packWaiting(files: List<Packed>, out: File, password: String?, now: (File) -> File = { it }, onProgress: suspend (Float) -> Unit) = withContext(Dispatchers.IO) {
        val total = files.sumOf { now(it.file).takeUnless { f -> f.isDirectory }?.length() ?: 0 }
        Space.check(out, total)
        val taken = HashSet<String>()
        var packed = 0L
        var done = false
        try {
            ZipOutputStream(FileOutputStream(out).buffered(), password?.toCharArray()).use { zip ->
                val buffer = ByteArray(64 * 1024)
                for (f in files) {
                    if (f.path.endsWith("/")) {
                        if (taken.add(f.path.lowercase())) zip.putNextEntry(ZipParameters().apply { fileNameInZip = f.path }).also { zip.closeEntry() }
                        continue
                    }
                    val file = now(f.file)
                    zip.putNextEntry(ZipParameters().apply {
                        fileNameInZip = free(f.path, taken)
                        compressionLevel = CompressionLevel.NORMAL
                        lastModifiedFileTime = file.lastModified()
                        if (password != null) {
                            isEncryptFiles = true
                            encryptionMethod = EncryptionMethod.AES
                            aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                        }
                    })
                    file.inputStream().use { from ->
                        while (true) {
                            ensureActive()
                            val n = from.read(buffer)
                            if (n < 0) break
                            zip.write(buffer, 0, n)
                            packed += n
                            onProgress(if (total == 0L) 1f else (packed.toFloat() / total).coerceAtMost(1f))
                        }
                    }
                    zip.closeEntry()
                }
            }
            ensureActive()
            done = true
        } catch (e: IOException) {
            throw IllegalStateException(if (Space.isShort(out)) Space.MESSAGE else "The ZIP couldn't be made. Try again.", e)
        } finally {
            if (!done) out.delete()
        }
    }

    private fun free(path: String, taken: MutableSet<String>): String {
        val folder = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val name = path.removePrefix(folder)
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        return (sequenceOf(path) + generateSequence(1) { it + 1 }.map { "$folder${name.take(dot)}_$it${name.drop(dot)}" }).first { taken.add(it.lowercase()) }
    }
}

/** Room on the phone, looked at before and while large files are written: 50 MiB always stay free. */
internal object Space {
    const val SPARE = 50L * 1024 * 1024
    const val MESSAGE = "The phone is too full for this. Make some room first."

    /** Replaced in tests. */
    var free: (File) -> Long = { it.usableSpace }

    /** Throws a sentence when [needed] bytes don't fit where [file] is or will be. */
    fun check(file: File, needed: Long = 0) = check(!isShort(file, needed)) { MESSAGE }

    fun isShort(file: File, needed: Long = 0): Boolean = free(if (file.isDirectory) file else file.absoluteFile.parentFile!!) <= needed + SPARE
}
