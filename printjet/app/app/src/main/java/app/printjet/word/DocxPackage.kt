package app.printjet.word

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/** A relationship from one part of the package to another, or to a web address. */
internal data class Rel(val id: String, val type: String, val target: String, val external: Boolean) {
    /** The kind, from the end of the type URI: "image", "header", "hyperlink"… */
    val kind: String get() = type.substringAfterLast('/')
}

/**
 * A Word (.docx, .docm, .dotx) file: a zip of XML parts (ECMA-376 Part 2, Open Packaging
 * Conventions). Part names are matched without regard to case, as OPC asks. Every part is read
 * with a size limit, so a "zip bomb" can't fill the phone's memory.
 */
internal class DocxPackage(val file: File) : Closeable {
    private val zip = ZipFile(file)
    private val entries: Map<String, ZipEntry> = zip.entries().asSequence()
        .filter { !it.isDirectory }
        .associateBy { it.name.trimStart('/').lowercase() }

    /** The main document part, from the package's own relationships ("word/document.xml" in practice). */
    val documentPath: String = rels("").values.firstOrNull { it.kind == "officeDocument" && !it.external }?.target
        ?: "word/document.xml"

    fun has(path: String) = entries.containsKey(path.trimStart('/').lowercase())

    /** A part's bytes, or null when it is missing or bigger than [limit]. */
    fun bytes(path: String, limit: Long = MAX_MEDIA): ByteArray? {
        val e = entries[path.trimStart('/').lowercase()] ?: return null
        if (e.size > limit) return null
        return zip.getInputStream(e).use { readLimited(it, limit) }
    }

    /**
     * A part to read from beginning to end, for sheets too long to hold; null when it is missing.
     * [onTooBig] is called, to throw, when more than [limit] bytes come out of the zip.
     */
    fun stream(path: String, limit: Long, onTooBig: () -> Nothing): InputStream? = entries[path.trimStart('/').lowercase()]?.let(zip::getInputStream)?.let { from ->
        object : java.io.FilterInputStream(from) {
            private var total = 0L

            private fun counted(n: Int): Int = n.also { total += maxOf(it, 0); if (total > limit) onTooBig() }

            override fun read(): Int = super.read().also { if (it >= 0) counted(1) }

            override fun read(b: ByteArray, off: Int, len: Int): Int = counted(super.read(b, off, len))
        }
    }

    /** Parses a part as XML; null when it is missing, too big or not well-formed. */
    fun xml(path: String): Element? {
        val data = bytes(path, MAX_XML) ?: return null
        return parseXml(data)
    }

    /** The relationships of [part] ("" for the package's own), by id. Targets are resolved to part names. */
    fun rels(part: String): Map<String, Rel> {
        val dir = part.substringBeforeLast('/', "")
        val relsPath = if (part.isEmpty()) "_rels/.rels" else "$dir/_rels/${part.substringAfterLast('/')}.rels".trimStart('/')
        val root = xml(relsPath) ?: return emptyMap()
        return root.kids("Relationship").mapNotNull { r ->
            val id = r.attr("Id") ?: return@mapNotNull null
            val target = r.attr("Target") ?: return@mapNotNull null
            val external = r.attr("TargetMode").equals("External", ignoreCase = true)
            Rel(id, r.attr("Type").orEmpty(), if (external) target else resolve(dir, target), external)
        }.associateBy { it.id }
    }

    override fun close() = zip.close()

    companion object {
        /** XML parts above this are refused (a real document.xml is rarely over a few MB). */
        const val MAX_XML = 64L * 1024 * 1024
        /** Pictures above this are left out. */
        const val MAX_MEDIA = 48L * 1024 * 1024

        /** "media/image1.png" from folder "word" -> "word/media/image1.png"; handles "/x" and "../x". */
        fun resolve(dir: String, target: String): String {
            val raw = if (target.startsWith("/")) target.trimStart('/') else if (dir.isEmpty()) target else "$dir/$target"
            val out = ArrayDeque<String>()
            for (seg in raw.replace('\\', '/').split('/')) {
                when (seg) {
                    "", "." -> {}
                    ".." -> out.removeLastOrNull()
                    else -> out.addLast(seg)
                }
            }
            return out.joinToString("/")
        }

        fun readLimited(input: InputStream, limit: Long): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > limit) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        /** Whether XML brings a DTD: Office files never do, and one could load files or grow without end. */
        private fun hasDtd(data: ByteArray): Boolean {
            val mark = "<!DOCTYPE"
            var at = 0
            for (b in data) {
                if (b == 0.toByte()) continue // UTF-16
                at = if (b == mark[at].code.toByte()) at + 1 else if (b == '<'.code.toByte()) 1 else 0
                if (at == mark.length) return true
            }
            return false
        }

        /** Namespace-aware DOM parse with DTDs and external entities refused. */
        fun parseXml(data: ByteArray): Element? = if (hasDtd(data)) null else runCatching {
            val f = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
                isValidating = false
            }
            // Not every parser knows every feature (Android's doesn't): each is best effort.
            for ((name, value) in listOf(
                "http://apache.org/xml/features/disallow-doctype-decl" to true,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false,
                "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false
            )) runCatching { f.setFeature(name, value) }
            f.newDocumentBuilder().parse(ByteArrayInputStream(data)).documentElement
        }.getOrNull()
    }
}

// ---- DOM helpers: elements by local name, so Strict OOXML's namespaces work too ----

internal val Element.ln: String get() = localName ?: nodeName.substringAfter(':')

internal fun Element.kids(): List<Element> {
    val out = ArrayList<Element>()
    var n: Node? = firstChild
    while (n != null) {
        if (n is Element) out += n
        n = n.nextSibling
    }
    return out
}

internal fun Element.kids(name: String): List<Element> = kids().filter { it.ln == name }

internal fun Element.kid(name: String): Element? {
    var n: Node? = firstChild
    while (n != null) {
        if (n is Element && n.ln == name) return n
        n = n.nextSibling
    }
    return null
}

/** The first descendant (depth first) named [name]. */
internal fun Element.find(name: String): Element? {
    for (k in kids()) {
        if (k.ln == name) return k
        k.find(name)?.let { return it }
    }
    return null
}

/** Every descendant named [name], in document order. */
internal fun Element.findAll(name: String, out: MutableList<Element> = ArrayList()): List<Element> {
    for (k in kids()) {
        if (k.ln == name) out += k
        k.findAll(name, out)
    }
    return out
}

/** An attribute by local name, whatever its namespace prefix (w:val, val, r:id…). */
internal fun Element.attr(name: String): String? {
    val a = attributes ?: return null
    for (i in 0 until a.length) {
        val n = a.item(i)
        val local = n.localName ?: n.nodeName.substringAfter(':')
        if (local == name) return n.nodeValue
    }
    return null
}

internal fun Element.v(): String? = attr("val")

/** A child's w:val. */
internal fun Element.kv(name: String): String? = kid(name)?.v()

/**
 * An on/off property (ST_OnOff): null when the element is absent, otherwise false for
 * val="0", "false" or "off" and true for anything else, including no val at all.
 */
internal fun Element.flag(name: String): Boolean? {
    val e = kid(name) ?: return null
    return when (e.v()?.lowercase()) {
        "0", "false", "off", "none" -> false
        else -> true
    }
}

/** A measure attribute as a number; "12pt", "1in", "5mm" and "50%" forms are understood too. */
internal fun Element.num(name: String): Double? = parseMeasure(attr(name))

internal fun parseMeasure(s: String?): Double? {
    if (s.isNullOrBlank()) return null
    val t = s.trim()
    t.toDoubleOrNull()?.let { return it }
    if (t.endsWith("%")) return t.dropLast(1).trim().toDoubleOrNull()
    // Universal measures (ST_UniversalMeasure), returned in twips.
    if (t.length < 3) return null
    val unit = t.takeLast(2)
    val n = t.dropLast(2).trim().toDoubleOrNull() ?: return null
    return when (unit) {
        "pt" -> n * 20
        "in" -> n * 1440
        "mm" -> n * 1440 / 25.4
        "cm" -> n * 1440 / 2.54
        "pc", "pi" -> n * 240
        else -> null
    }
}

/** Twentieths of a point (dxa) to points. */
internal fun twips(v: Double?): Double? = v?.div(20.0)

/** English Metric Units to points. */
internal fun emu(v: Double?): Double? = v?.div(12700.0)

/** The text inside an element and its descendants. */
internal fun Element.allText(): String = textContent ?: ""
