package app.printjet.convert

import java.io.Closeable
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The parts of a Word, Excel or PowerPoint file, or files, on their way into one ZIP. */
internal class OfficeZip(out: File) : Closeable {

    private val zip = ZipOutputStream(out.outputStream().buffered())

    /** A part that is XML; [xml] is without its first line. */
    fun part(name: String, xml: String) = put(name, Deflater.DEFAULT_COMPRESSION) { it.write("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n$xml".toByteArray()) }

    /** Something packed already, such as a JPEG: it goes in as it is. */
    fun packed(name: String, write: (java.io.OutputStream) -> Unit) = put(name, Deflater.NO_COMPRESSION, write)

    private fun put(name: String, level: Int, write: (java.io.OutputStream) -> Unit) {
        zip.setLevel(level)
        zip.putNextEntry(ZipEntry(name))
        write(zip)
        zip.closeEntry()
    }

    /** What each part is ([types]: its path to its content type), and where the document starts. */
    fun contents(types: Map<String, String>, document: String, defaults: Map<String, String> = emptyMap()) {
        val known = mapOf("rels" to "application/vnd.openxmlformats-package.relationships+xml", "xml" to "application/xml") + defaults
        part(
            "[Content_Types].xml",
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                known.entries.joinToString("") { "<Default Extension=\"${it.key}\" ContentType=\"${it.value}\"/>" } +
                types.entries.joinToString("") { "<Override PartName=\"/${it.key}\" ContentType=\"${it.value}\"/>" } + "</Types>"
        )
        links("_rels/.rels", listOf("officeDocument" to document))
    }

    /** What a part refers to: kinds and paths; the first is rId1. */
    fun links(name: String, to: List<Pair<String, String>>) = part(
        name,
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            to.mapIndexed { i, (kind, path) -> "<Relationship Id=\"rId${i + 1}\" Type=\"$OFFICE/relationships/$kind\" Target=\"$path\"/>" }.joinToString("") + "</Relationships>"
    )

    override fun close() = zip.close()

    companion object {
        const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006"

        /** Escaped, and without what XML 1.0 can't hold: control signs and halves of characters. */
        fun esc(s: String): String = buildString(s.length + 16) {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '&' -> append("&amp;")
                    c == '<' -> append("&lt;")
                    c == '>' -> append("&gt;")
                    c == '"' -> append("&quot;")
                    c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> append(c).append(s[++i])
                    c.isSurrogate() || c == '\uFFFE' || c == '\uFFFF' || (c < ' ' && c != '\t' && c != '\n') -> {}
                    else -> append(c)
                }
                i++
            }
        }
    }
}
