package app.printjet.word

import app.printjet.office.OleFile
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipFile

/** Recognises Word files by their contents, whatever they are called or however they were shared. */
object WordFile {

    enum class Kind {
        /** Word 2007 and later (.docx, .docm, .dotx): converted. */
        DOCX,
        /** Word 97–2003 (.doc): converted (office/DocReader.kt). */
        DOC,
        /** A Word file with a password. */
        ENCRYPTED,
        /** Rich Text Format, often saved as .doc: converted (office/RtfReader.kt). */
        RTF,
        /** A web page saved with a .doc name (some sites and older tools make these): converted. */
        HTML,
        /** An OpenDocument text file (.odt). */
        ODT,
        /** Not a document this recognises. */
        OTHER
    }

    /**
     * MIME types Word files are shared with, as Office registers them. Android matches MIME types
     * case by case, so the file picker is also given the lowercase spelling some apps use.
     */
    val pickerTypes = arrayOf(
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
        "application/vnd.ms-word.document.macroEnabled.12",
        "application/vnd.ms-word.template.macroEnabled.12",
        "application/vnd.ms-word.document.macroenabled.12",
        "application/vnd.ms-word.template.macroenabled.12"
    )

    /** [pickerTypes] in lowercase, to compare with. */
    val mimeTypes: Set<String> = pickerTypes.map { it.lowercase() }.toSet()

    private val extensions = setOf("docx", "docm", "dotx", "dotm", "doc", "dot")

    /** Whether a file shared as [mime] and named [name] claims to be a Word file. */
    fun claims(mime: String?, name: String?): Boolean =
        mime?.lowercase()?.substringBefore(';')?.trim() in mimeTypes ||
            name?.substringAfterLast('.', "")?.lowercase() in extensions

    /** What [f] really is, from its first bytes (and, for zips and OLE files, what is inside). */
    fun sniff(f: File): Kind {
        val head = ByteArray(8)
        val n = runCatching { f.inputStream().use { it.read(head) } }.getOrDefault(-1)
        if (n < 4) return Kind.OTHER
        if (head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2] == 3.toByte() && head[3] == 4.toByte()) return zipKind(f)
        if (n >= 8 && head.contentEquals(OLE)) return oleKind(f)
        val start = runCatching { f.inputStream().use { s -> ByteArray(512).let { b -> String(b, 0, s.read(b).coerceAtLeast(0), Charsets.ISO_8859_1) } } }.getOrDefault("")
        val text = start.trimStart('\uFEFF', '\u00EF', '\u00BB', '\u00BF', ' ', '\r', '\n', '\t')
        if (text.startsWith("{\\rtf")) return Kind.RTF
        val lower = text.lowercase()
        if (Regex("(?m)^mime-version:").containsMatchIn(lower) && "content-type:" in lower) return Kind.HTML
        if (lower.startsWith("<html") || lower.startsWith("<!doctype html") || (lower.startsWith("<?xml") && lower.contains("<html"))) return Kind.HTML
        return Kind.OTHER
    }

    private fun zipKind(f: File): Kind = runCatching {
        ZipFile(f).use { z ->
            val names = z.entries().asSequence().map { it.name.lowercase() }.toSet()
            when {
                "word/document.xml" in names -> Kind.DOCX
                "[content_types].xml" in names && z.getInputStream(z.getEntry(z.entries().asSequence().first { it.name.equals("[Content_Types].xml", true) }.name))
                    .use { String(readUpTo(it, 256 * 1024), Charsets.UTF_8) }.contains("wordprocessingml.document.main") -> Kind.DOCX
                "mimetype" in names && z.getInputStream(z.getEntry("mimetype")).use { String(readUpTo(it, 100), Charsets.US_ASCII) }.contains("opendocument.text") -> Kind.ODT
                else -> Kind.OTHER
            }
        }
    }.getOrDefault(Kind.OTHER)

    /**
     * An OLE compound file is an old .doc, or a newer Word file locked with a password (its
     * contents sit in an "EncryptedPackage" stream). The stream names are in the file's
     * directory, in UTF-16; when that is damaged the whole file is searched for them.
     */
    private fun oleKind(f: File): Kind {
        // Its directory says it exactly: a spreadsheet can have a Word file in it.
        runCatching { OleFile(f) }.getOrNull()?.let { ole ->
            if ("EncryptedPackage" in ole) return Kind.ENCRYPTED
            if ("Workbook" in ole || "Book" in ole) return Kind.OTHER
            if ("WordDocument" in ole) return Kind.DOC
        }
        val encrypted = "EncryptedPackage".toByteArray(Charsets.UTF_16LE)
        val word = "WordDocument".toByteArray(Charsets.UTF_16LE)
        var sawWord = false
        runCatching {
            RandomAccessFile(f, "r").use { raf ->
                val buf = ByteArray(1 shl 16)
                val overlap = encrypted.size
                var pos = 0L
                val limit = minOf(raf.length(), 64L shl 20)
                while (pos < limit) {
                    raf.seek(pos)
                    val n = raf.read(buf)
                    if (n <= 0) break
                    if (indexOf(buf, n, encrypted) >= 0) return Kind.ENCRYPTED
                    if (indexOf(buf, n, word) >= 0) sawWord = true
                    pos += (n - overlap).coerceAtLeast(1)
                }
            }
        }
        return if (sawWord) Kind.DOC else Kind.OTHER
    }

    private fun readUpTo(s: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < max) {
            val n = s.read(buf, 0, minOf(buf.size, max - out.size()))
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun indexOf(buf: ByteArray, n: Int, pat: ByteArray): Int {
        outer@ for (i in 0..n - pat.size) {
            for (j in pat.indices) if (buf[i + j] != pat[j]) continue@outer
            return i
        }
        return -1
    }

    private val OLE = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())

    /** Why a recognised file can't be converted, in words for the person; null when it can. */
    fun refusal(kind: Kind): String? = when (kind) {
        Kind.DOCX, Kind.HTML, Kind.DOC, Kind.RTF -> null
        Kind.ENCRYPTED -> "This Word file is locked with a password. Open it in Word, remove the password (or save it as PDF) and share it again."
        Kind.ODT -> "This is an OpenDocument file (.odt), which PrintJet can't read yet. Save it as .docx or PDF and share it again."
        Kind.OTHER -> "This file doesn't look like a Word document PrintJet can read."
    }
}
