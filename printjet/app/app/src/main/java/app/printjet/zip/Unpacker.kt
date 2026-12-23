package app.printjet.zip

import app.printjet.files.Library
import com.github.junrar.Archive
import com.github.junrar.ArchiveOptions
import com.github.junrar.RarFormat
import com.github.junrar.exception.MissingNextVolumeException
import com.github.junrar.exception.MissingPreviousVolumeException
import com.github.junrar.exception.RarException
import com.github.junrar.exception.UnsupportedDictionarySizeException
import com.github.junrar.exception.UnsupportedRarEncryptedException
import com.github.junrar.exception.UnsupportedRarMethodException
import com.github.junrar.exception.UnsupportedRarVersionException
import com.github.junrar.exception.WrongPasswordException
import com.github.junrar.rarfile.FileHeader as RarHeader
import com.github.junrar.rarfile.HostSystem
import com.github.junrar.rarfile.rar5.Rar5RedirType
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.zip.GZIPInputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.FileHeader

/** The archive needs a password, or the one given is wrong. */
class LockedArchiveException(val wrong: Boolean) : Exception(if (wrong) "Wrong password." else "This archive has a password.")

/**
 * Something that was in an archive: its [name] without an ending, the names of the [folders]
 * around it, and the [file], which has the ending; null for a folder. The names are safe.
 */
class Unpacked(val folders: List<String>, val name: String, val file: File?)

/** Unpacks ZIP and RAR (also with a password), TAR and GZ archives. What an archive is, its first bytes say. */
object Unpacker {

    /** Archives with more files than this are refused. */
    internal const val MAX_FILES = 10_000

    /** A small archive that turns into very much is made to fill phones: past [BOMB_FROM] bytes, no more than this many times its size. */
    private const val BOMB_RATIO = 200
    private const val BOMB_FROM = 500_000_000L

    /** The memory a RAR may take to unpack; it says itself how much it wants. */
    internal var mostMemory: () -> Long = { Runtime.getRuntime().maxMemory() / 2 }

    /**
     * Unpacks [archive], which the user knows as [fileName], into the folder [into]: every file gets a folder
     * of its own there, so nothing an archive calls its files can lead elsewhere. Can be cancelled.
     * Throws a [LockedArchiveException], or a sentence for the user; the caller clears [into].
     */
    suspend fun unpack(archive: File, fileName: String, into: File, password: String? = null, onProgress: (Float) -> Unit = {}): List<Unpacked> = withContext(Dispatchers.IO) {
        into.mkdirs()
        Space.check(into, archive.length())
        var total: Long? = null
        val made = Made(into, maxOf(BOMB_FROM, archive.length() * BOMB_RATIO)) { written -> total?.let { onProgress((written.toFloat() / it).coerceAtMost(1f)) } }
        try {
            when (typeOf(archive)) {
                Type.ZIP -> zip(archive, password, made) { total = it }
                Type.TAR -> tar(archive.inputStream().counted(archive.length(), onProgress), made)
                Type.GZ -> GZIPInputStream(archive.inputStream().counted(archive.length(), onProgress), BUFFER).buffered(BUFFER).use { s ->
                    if (isTar(s)) tar(s, made) else made.add(listOf(fileName.dropLast(if (fileName.endsWith(".gz", ignoreCase = true)) 3 else 0)), s)
                }
                Type.RAR -> rar(archive, password, made) { total = it }
                Type.SEVEN_ZIP -> error("7z archives can't be unpacked here. ZIP, RAR, TAR and GZ can.")
                null -> error("This isn't an archive that can be unpacked here. ZIP, RAR, TAR and GZ are.")
            }
        } catch (e: ZipException) {
            throw if (e.type == ZipException.Type.UNKNOWN_COMPRESSION_METHOD || e.type == ZipException.Type.UNSUPPORTED_ENCRYPTION) IllegalStateException(FOREIGN, e)
            else broken(into, e)
        } catch (e: IOException) {
            throw broken(into, e)
        } catch (e: RarException) {
            throw broken(into, e)
        } catch (e: OutOfMemoryError) {
            throw broken(into, e)
        }
        check(made.list.isNotEmpty()) { "This archive is empty." }
        made.list
    }

    private const val FOREIGN = "This archive is packed in a way that isn't supported."
    private const val PART = "This is one part of an archive in several files. It can't be unpacked here."

    private fun broken(into: File, e: Throwable) = IllegalStateException(
        // What goes wrong while a file comes out of a RAR arrives as the cause of something else.
        when (val cause = if (e is IOException) e.cause ?: e else e) {
            is UnsupportedDictionarySizeException, is OutOfMemoryError -> "This archive needs more memory than this phone has."
            is MissingPreviousVolumeException, is MissingNextVolumeException -> PART
            else -> if (isForeign(cause)) FOREIGN else if (Space.isShort(into)) Space.MESSAGE else "This archive couldn't be unpacked. It may be damaged."
        }, e
    )

    /** A RAR of a kind that can't be read here, whatever its password. */
    private fun isForeign(e: Throwable) = e is UnsupportedRarVersionException || e is UnsupportedRarMethodException || e is UnsupportedRarEncryptedException

    /** What a Mac puts beside the files. */
    private fun isExtra(path: List<String>) = path.any { it == "__MACOSX" || it == ".DS_Store" }

    private enum class Type { ZIP, TAR, GZ, RAR, SEVEN_ZIP }

    private fun typeOf(archive: File): Type? = archive.inputStream().buffered(BUFFER).use { s ->
        s.mark(BLOCK)
        val b = ByteArray(6)
        s.fill(b)
        s.reset()
        val start = String(b, Charsets.ISO_8859_1)
        when {
            start.startsWith("PK") -> Type.ZIP
            start.startsWith("\u001F\u008B") -> Type.GZ
            start.startsWith("Rar!") -> Type.RAR
            start.startsWith("7z\u00BC\u00AF") -> Type.SEVEN_ZIP
            isTar(s) -> Type.TAR
            else -> null
        }
    }

    /** The files as they come out, each in its own folder under a harmless name. */
    private class Made(private val into: File, private val most: Long, private val onWritten: (Long) -> Unit = {}) {
        val list = mutableListOf<Unpacked>()
        private var written = 0L

        /** [path] as the archive has it; its last part is a folder if there is no [from]. */
        suspend fun add(path: List<String>, from: InputStream?, size: Long = 0) {
            coroutineContext.ensureActive()
            // Up and down the folders isn't for archives to say.
            val parts = path.filter { it.isNotBlank() && it != "." && it != ".." }
            if (parts.isEmpty() || isExtra(path)) return
            check(list.size < MAX_FILES) { "This archive has more than $MAX_FILES files. That is too many to unpack here." }
            val names = parts.map(Library::clean)
            if (from == null) {
                list += Unpacked(names.dropLast(1), names.last(), null)
                return
            }
            Space.check(into, size)
            val name = parts.last().trimStart('.', ' ')
            // Something short and plain after a dot is an ending; "Letter to Mr. Smith" has none.
            val ending = name.substringAfterLast('.', "").takeIf { it.length in 1..10 && it.all(Char::isLetterOrDigit) && name.length > it.length + 1 }.orEmpty()
            val file = File(File(into, "${list.size}").apply { mkdirs() }, if (ending.isEmpty()) "file" else "file.$ending")
            file.outputStream().use { out ->
                val buffer = ByteArray(BUFFER)
                var sinceCheck = 0
                while (true) {
                    coroutineContext.ensureActive()
                    val n = from.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    written += n
                    onWritten(written)
                    sinceCheck += n
                    check(written <= most) { "This archive would fill the phone: it holds far more than its size. It wasn't unpacked." }
                    if (sinceCheck > 8_000_000) {
                        Space.check(into)
                        sinceCheck = 0
                    }
                }
            }
            list += Unpacked(names.dropLast(1), Library.clean(if (ending.isEmpty()) name else name.dropLast(ending.length + 1)), file)
        }
    }

    private suspend fun zip(archive: File, password: String?, made: Made, onTotal: (Long) -> Unit) = ZipFile(archive).use { zip ->
        // Latin 1 keeps the bytes of the names, for nameOf to read: many in UTF-8 aren't marked as such.
        zip.charset = Charsets.ISO_8859_1
        check(!zip.isSplitArchive) { PART }
        val headers = zip.fileHeaders
        if (headers.any { it.isEncrypted } && password == null) throw LockedArchiveException(wrong = false)
        zip.setPassword(password?.toCharArray())
        onTotal(headers.sumOf { it.uncompressedSize }.coerceAtLeast(1))
        var opened = false
        for (h in headers) {
            if (isLink(h)) continue
            val path = nameOf(h.fileName.toByteArray(Charsets.ISO_8859_1)).split('/', '\\')
            if (h.isDirectory || path.last().isEmpty()) {
                made.add(path, null)
                continue
            }
            try {
                zip.getInputStream(h).use { made.add(path, it, h.uncompressedSize) }
            } catch (e: ZipException) {
                // The old way of locking notices a wrong password only by what comes out.
                if (h.isEncrypted && !opened && e.type != ZipException.Type.UNKNOWN_COMPRESSION_METHOD) throw LockedArchiveException(wrong = true)
                throw e
            }
            opened = opened || h.isEncrypted
        }
    }

    /**
     * Opens a RAR of any version up to 7. A [password] is there only after it was asked for, so if the archive then
     * doesn't open, it's the wrong one. Throws a [LockedArchiveException] if even the names are locked.
     */
    internal fun openRar(archive: File, password: String? = null): Archive {
        val options = ArchiveOptions.builder().maxDictionarySize(mostMemory())
        if (password != null) options.password(password)
        val rar = try {
            Archive(archive, options.build())
        } catch (e: RarException) {
            throw if (password != null || e is WrongPasswordException) LockedArchiveException(wrong = password != null) else e
        }
        val problem = when {
            // With locked names the older kind opens all the same, with nothing in it.
            rar.isEncrypted && rar.fileHeaders.isEmpty() -> LockedArchiveException(wrong = password != null)
            rar.hasBrokenHeaders() -> IOException("some of its files can't be read")
            else -> return rar
        }
        rar.close()
        throw problem
    }

    private suspend fun rar(archive: File, password: String?, made: Made, onTotal: (Long) -> Unit) = openRar(archive, password).use { rar ->
        val headers = rar.fileHeaders
        check(headers.none { it.isSplitBefore || it.isSplitAfter }) { PART }
        if (headers.any { it.isEncrypted } && password == null) throw LockedArchiveException(wrong = false)
        onTotal(headers.sumOf(::sizeOf).coerceAtLeast(1))
        val files = HashMap<String, File>()
        val buffer = ByteArray(BUFFER)
        var opened = false
        for (h in headers) {
            val path = h.fileName.split('/', '\\')
            val before = made.list.size
            when {
                h.isDirectory -> made.add(path, null)
                // The same file twice is kept once; the second one only says where.
                isCopy(h) -> if (!isExtra(path)) {
                    val same = files[h.redirection.target] ?: throw IOException("the same as a file that isn't there")
                    same.inputStream().use { made.add(path, it, same.length()) }
                }
                isLink(h) -> {}
                else -> try {
                    rar.getInputStream(h).use { s ->
                        made.add(path, s, sizeOf(h))
                        // To its end, also if it isn't wanted: the library is still at it otherwise when the next one begins.
                        while (s.read(buffer) >= 0) coroutineContext.ensureActive()
                    }
                    opened = opened || h.isEncrypted && sizeOf(h) > 0
                } catch (e: IOException) {
                    val cause = e.cause
                    // The older kind notices a wrong password only by what comes out, or by the memory that would take.
                    val garbled = h.isEncrypted && !opened && rar.format != RarFormat.RAR50 && (cause is RarException || cause is OutOfMemoryError) && !isForeign(cause)
                    if (cause is WrongPasswordException || garbled) throw LockedArchiveException(wrong = true)
                    throw e
                }
            }
            if (made.list.size > before) made.list.last().file?.let { files[h.fileName] = it }
        }
    }

    private fun sizeOf(h: RarHeader): Long = if (h.isUnpSizeUnknown) 0 else h.fullUnpackSize.coerceAtLeast(0)

    private fun isCopy(h: RarHeader) = h.redirection?.type == Rar5RedirType.FILE_COPY || h.redirection?.type == Rar5RedirType.HARDLINK

    /** A link of a Unix or Windows system: it only points to another file. */
    internal fun isLink(h: RarHeader) = !isCopy(h) && (h.redirection != null || h.hostOS == HostSystem.unix && h.fileAttr and 0xF000 == 0xA000)

    /** A link of a Unix system: it only points to another file. */
    private fun isLink(h: FileHeader) = h.versionMadeBy shr 8 == 3 && (h.externalFileAttributes?.getOrNull(3)?.toInt() ?: 0) and 0xF0 == 0xA0

    /** The files of a TAR: blocks of 512 bytes, one with the name and size before each file. Long names come before it as files of their own. */
    private suspend fun tar(from: InputStream, made: Made) {
        val head = ByteArray(BLOCK)
        var longName: String? = null
        var longSize: Long? = null
        while (from.fill(head) == BLOCK && head.any { it != 0.toByte() }) {
            if (!isTarHead(head)) throw IOException("not a TAR header")
            val size = longSize?.takeIf { head[156].toInt().toChar() !in "xgLK" } ?: number(head, 124, 12)
            val rest = Part(from, size)
            when (val type = head[156].toInt().toChar()) {
                'L' -> longName = nameOf(rest.small()).trimEnd('\u0000')
                'x' -> {
                    val more = records(rest.small())
                    more["path"]?.let { longName = it }
                    more["size"]?.toLongOrNull()?.let { longSize = it }
                }
                'g', 'K' -> {}
                else -> {
                    val ustar = String(head, 257, 5, Charsets.ISO_8859_1) == "ustar" && head[262] == 0.toByte()
                    val before = if (ustar) text(head, 345, 155) else ""
                    val name = longName ?: (if (before.isEmpty()) "" else "$before/") + text(head, 0, 100)
                    longName = null
                    longSize = null
                    if (type == '5' || name.endsWith("/")) made.add(name.split('/'), null)
                    // Links and devices are left out.
                    else if (type == '0' || type == '\u0000' || type == '7') made.add(name.split('/'), rest, size)
                }
            }
            rest.finish((BLOCK - size % BLOCK) % BLOCK)
        }
    }

    /** The next [left] bytes of a TAR. */
    private class Part(private val from: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = from.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw EOFException("the TAR ends too early")
            left -= n
            return n
        }

        fun small(): ByteArray = if (left > 1_000_000) throw IOException("a name of $left bytes") else readBytes()

        /** Past what wasn't read, and past the [padding]. */
        fun finish(padding: Long) {
            left += padding
            val buffer = ByteArray(BUFFER)
            while (read(buffer, 0, BUFFER) >= 0) { /* on */ }
        }
    }

    private fun isTar(s: InputStream): Boolean {
        s.mark(BLOCK)
        val b = ByteArray(BLOCK)
        val n = s.fill(b)
        s.reset()
        return n == BLOCK && isTarHead(b)
    }

    /** Its bytes add up to the number it carries. */
    private fun isTarHead(b: ByteArray): Boolean {
        val said = runCatching { number(b, 148, 8) }.getOrNull() ?: return false
        return b[0] != 0.toByte() && said == b.indices.sumOf { (if (it in 148..155) ' '.code else b[it].toInt() and 0xFF).toLong() }
    }

    /** In octal digits, or for large ones in plain bytes after a mark. */
    private fun number(b: ByteArray, at: Int, length: Int): Long {
        val n = if (b[at].toInt() and 0x80 != 0) (at + length - 8 until at + length).fold(0L) { n, i -> (n shl 8) or (b[i].toLong() and 0xFF) }
        else String(b, at, length, Charsets.ISO_8859_1).trim(' ', '\u0000').ifEmpty { "0" }.toLongOrNull(8) ?: throw IOException("not a number")
        if (n < 0) throw IOException("a size below 0")
        return n
    }

    private fun text(b: ByteArray, at: Int, length: Int): String = nameOf(b.copyOfRange(at, at + length).takeWhile { it != 0.toByte() }.toByteArray())

    /** Lines such as "30 path=Bills/March.pdf", each starting with its own length. */
    private fun records(b: ByteArray): Map<String, String> = buildMap {
        var at = 0
        while (at < b.size) {
            val space = (at until b.size).firstOrNull { b[it] == ' '.code.toByte() } ?: break
            val length = String(b, at, space - at, Charsets.ISO_8859_1).toIntOrNull() ?: break
            if (length <= space - at || at + length > b.size) break
            val line = String(b, space + 1, at + length - space - 2, Charsets.UTF_8)
            put(line.substringBefore('='), line.substringAfter('=', ""))
            at += length
        }
    }

    /** A name in UTF-8, as nearly all are today, or else in the letters of the first PCs, as ZIP once had it. */
    internal fun nameOf(b: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString()
    } catch (e: CharacterCodingException) {
        String(CharArray(b.size) { i -> b[i].toInt().let { if (it >= 0) it.toChar() else PC_LETTERS[it + 128] } })
    }

    /** Code page 437 from 128 on; Android doesn't have it. */
    private const val PC_LETTERS = "ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■\u00A0"

    private const val BLOCK = 512
    private const val BUFFER = 64 * 1024

    /** As much of [b] as there is. */
    private fun InputStream.fill(b: ByteArray): Int {
        var at = 0
        while (at < b.size) {
            val n = read(b, at, b.size - at)
            if (n < 0) break
            at += n
        }
        return at
    }

    /** Tells how far into the archive the reading is. */
    private fun InputStream.counted(total: Long, onProgress: (Float) -> Unit): InputStream = BufferedInputStream(object : FilterInputStream(this) {
        private var at = 0L
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) { at += it; onProgress(at.toFloat() / total) } }
    }, BUFFER)
}
