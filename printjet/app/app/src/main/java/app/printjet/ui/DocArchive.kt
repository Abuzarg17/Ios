package app.printjet.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.printjet.files.Kind
import app.printjet.zip.LockedArchiveException
import app.printjet.zip.Unpacker
import com.github.junrar.exception.RarException
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import net.lingala.zip4j.ZipFile

/** A file in an archive; [size] is -1 if the archive doesn't say. */
data class ArchivedFile(val path: String, val size: Long)

/** What is in an archive: [files], by their paths. There are [more] than are listed, or it needs a password; without any files, their names are [locked] too. */
class ArchiveList(val files: List<ArchivedFile>, val more: Boolean = false, val locked: Boolean = false)

/** Looks into archives without unpacking them. */
object Archives {

    private const val MOST = 5000

    /** A packed .tar is unpacked in passing to find its names; not without end. */
    private const val MOST_BYTES = 2_000_000_000L

    /** Kinds PrintJet can neither list nor unpack. */
    fun isForeign(extension: String) = extension.equals("7z", ignoreCase = true)

    /** Blocking. Throws a sentence for the user. [goOn] is asked between files; it may throw. */
    fun list(file: File, goOn: () -> Unit = {}): ArchiveList {
        check(!isForeign(file.extension)) { "PrintJet can't look into .${file.extension.lowercase()} files." }
        return try {
            when (file.extension.lowercase()) {
                "zip" -> zip(file)
                "rar" -> rar(file)
                "tar" -> stream(file).use { tar(it, goOn) }
                else -> gz(file, goOn)
            }
        } catch (e: java.io.IOException) {
            error("This archive is damaged and can't be opened.")
        } catch (e: RarException) {
            error("This archive is damaged and can't be opened.")
        }
    }

    private fun stream(file: File) = BufferedInputStream(FileInputStream(file), 64 * 1024)

    /** What macOS adds is nothing the user packed. */
    private fun wanted(path: String) = path.isNotEmpty() && !path.endsWith("/") && !path.startsWith("__MACOSX/") && path.substringAfterLast('/') != ".DS_Store"

    private fun listed(all: List<ArchivedFile>, locked: Boolean = false, more: Boolean = false): ArchiveList {
        val sorted = all.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.path })
        return ArchiveList(sorted.take(MOST), more || sorted.size > MOST, locked)
    }

    private fun zip(file: File): ArchiveList = ZipFile(file).use { zip ->
        if (!zip.isValidZipFile) throw java.io.IOException("not a ZIP")
        val files = zip.fileHeaders.filter { !it.isDirectory && wanted(it.fileName) }
        listed(files.map { ArchivedFile(it.fileName, it.uncompressedSize) }, locked = files.any { it.isEncrypted })
    }

    private fun rar(file: File): ArchiveList = try {
        Unpacker.openRar(file).use { rar ->
            val files = rar.fileHeaders.map { it to it.fileName.replace('\\', '/') }.filter { (h, path) -> !h.isDirectory && !Unpacker.isLink(h) && wanted(path) }
            listed(files.map { (h, path) -> ArchivedFile(path, h.fullUnpackSize) }, locked = files.any { (h) -> h.isEncrypted })
        }
    } catch (e: LockedArchiveException) {
        ArchiveList(emptyList(), locked = true)
    }

    private fun gz(file: File, goOn: () -> Unit): ArchiveList {
        fun open() = BufferedInputStream(GZIPInputStream(stream(file)), 64 * 1024)
        val isTar = open().use { s ->
            val head = ByteArray(BLOCK)
            var n = 0
            while (n < BLOCK) n += s.read(head, n, BLOCK - n).also { if (it < 0) return@use false }
            String(head, 257, 5, Charsets.US_ASCII) == "ustar" || file.name.lowercase().let { it.endsWith(".tar.gz") || it.endsWith(".tgz") }
        }
        return if (isTar) open().use { tar(it, goOn) } else listed(listOf(ArchivedFile(file.nameWithoutExtension, -1)))
    }

    private fun tar(input: InputStream, goOn: () -> Unit): ArchiveList {
        val data = DataInputStream(input)
        val files = mutableListOf<ArchivedFile>()
        val head = ByteArray(BLOCK)
        var name: String? = null // a long one, from the entry before
        var read = 0L
        while (true) {
            goOn()
            val first = data.read()
            if (first < 0) break
            head[0] = first.toByte()
            data.readFully(head, 1, BLOCK - 1)
            if (head.all { it == 0.toByte() }) break
            val sum = head.indices.sumOf { if (it in 148..155) 32 else head[it].toInt() and 0xFF }
            if (number(head, 148, 8) != sum.toLong()) throw java.io.IOException("not a TAR")
            val size = number(head, 124, 12)
            if (size < 0) throw java.io.IOException("not a TAR")
            val padded = (size + BLOCK - 1) / BLOCK * BLOCK
            val type = head[156].toInt().toChar()
            if (type == 'L' || type == 'x') {
                if (padded > 1_000_000) throw java.io.IOException("name too long")
                val text = String(ByteArray(padded.toInt()).also(data::readFully), 0, size.toInt(), Charsets.UTF_8)
                if (type == 'L') name = text.trimEnd('\u0000')
                else Regex("(?m)^\\d+ path=(.*)$").find(text)?.let { name = it.groupValues[1] }
                continue
            }
            val ustar = text(head, 257, 5) == "ustar"
            val short = listOf(if (ustar && head[262] == 0.toByte()) text(head, 345, 155) else "", text(head, 0, 100)).filter { it.isNotEmpty() }.joinToString("/")
            val path = (name ?: short).removePrefix("./")
            if (type == '0' || type == '\u0000' || type == '7') if (wanted(path)) files += ArchivedFile(path, size)
            if (type != 'g') name = null
            read += padded
            if (files.size > MOST || read > MOST_BYTES) return listed(files, more = true)
            var left = padded
            while (left > 0) {
                val n = data.skip(left)
                if (n > 0) left -= n else { data.readByte(); left-- }
            }
        }
        return listed(files)
    }

    private fun text(b: ByteArray, at: Int, length: Int) = String(b, at, length, Charsets.UTF_8).substringBefore('\u0000')

    /** Octal digits, or for very big files a plain number with its first bit set. */
    private fun number(b: ByteArray, at: Int, length: Int): Long =
        if (b[at] < 0) (1 until length).fold(0L) { n, i -> (n shl 8) or (b[at + i].toLong() and 0xFF) }
        else text(b, at, length).trim().ifEmpty { "0" }.toLongOrNull(8) ?: -1

    private const val BLOCK = 512
}

/** An icon for a file that has no picture of its own. */
internal val Kind.look: ImageVector
    get() = when (this) {
        Kind.PDF -> Icons.Outlined.PictureAsPdf
        Kind.PICTURE -> Icons.Outlined.Image
        Kind.WORD, Kind.TEXT -> Icons.Outlined.Description
        Kind.EXCEL -> Icons.Outlined.TableChart
        Kind.SLIDES -> Icons.Outlined.Slideshow
        Kind.ARCHIVE -> Icons.Outlined.FolderZip
        Kind.MEDIA -> Icons.Outlined.PlayCircle
        Kind.OTHER -> Icons.AutoMirrored.Outlined.InsertDriveFile
    }

/** The files in an archive; nothing is unpacked yet. */
@Composable
internal fun ArchiveView(list: ArchiveList, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    WithSidePadding(modifier.fillMaxSize()) { side -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = side - 16.dp)) {
        item {
            val n = list.files.size
            val count = if (list.more) "More than $n files. These are the first." else if (n == 1) "1 file" else "$n files"
            Text(
                if (list.locked && n == 0) "The names of the files are locked too. The password is asked when you unpack."
                else if (list.locked) "$count. The password is asked when you unpack." else count,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
            )
        }
        items(list.files) { f ->
            val size = f.size.takeIf { it >= 0 }?.let { android.text.format.Formatter.formatShortFileSize(context, it) }
            Row2(
                f.path.substringAfterLast('/'),
                listOfNotNull(f.path.substringBeforeLast('/', "").ifEmpty { null }, size).joinToString(" · ").ifEmpty { null },
                leading = { IconBadge(Kind.of(f.path.substringAfterLast('.', "")).look) }
            )
            RowDivider()
        }
    } }
}
