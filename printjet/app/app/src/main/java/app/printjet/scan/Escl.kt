package app.printjet.scan

import java.io.ByteArrayInputStream
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * eSCL (AirScan), the scan protocol of Mopria and Apple's AirScan: plain HTTP(S) with XML.
 *
 *   GET  /eSCL/ScannerCapabilities  what the scanner can do (sources, colours, resolutions, formats)
 *   GET  /eSCL/ScannerStatus        Idle / Processing, and whether the feeder has paper
 *   POST /eSCL/ScanJobs             a ScanSettings document; 201 with the job in Location
 *   GET  <job>/NextDocument         one page (or document) at a time, 404 when there are no more
 *   DELETE <job>                    cancels
 *
 * Pure Kotlin and javax.xml (no Android classes), so it is checked on the JVM in EsclTest.
 * Ported from the iPhone app's Scan/ESCL.swift, so both apps send the same settings.
 */
object Escl {

    const val SCAN_NS = "http://schemas.hp.com/imaging/escl/2011/05/03"
    const val PWG_NS = "http://www.pwg.org/schemas/2010/12/sm"

    enum class Source(val label: String, val wire: String) {
        PLATEN("Glass", "Platen"),
        FEEDER("Feeder", "Feeder")
    }

    enum class ColorMode(val label: String, val wire: String, val intent: String) {
        COLOR("Colour", "RGB24", "Photo"),
        GRAY("Grey", "Grayscale8", "Document"),
        BLACK_WHITE("Black & white", "BlackAndWhite1", "Document")
    }

    /** What the scan is saved as; the scanner itself is asked for JPEG pages (see [requestFormat]). */
    enum class Format(val label: String, val mime: String, val extension: String) {
        PDF("PDF", "application/pdf", "pdf"),
        JPEG("JPEG", "image/jpeg", "jpg")
    }

    /** Width and height in 300ths of an inch, eSCL's unit. */
    enum class Size(val label: String, val width: Int, val height: Int) {
        A4("A4", 2480, 3508), // 210 x 297 mm
        LETTER("Letter", 2550, 3300); // 8.5 x 11 in

        companion object {
            fun defaultFor(country: String): Size =
                if (country.uppercase() in setOf("US", "CA", "MX", "PH", "CL", "CO", "VE", "GT", "PR")) LETTER else A4
        }
    }

    val resolutions = listOf(150, 300, 600)

    /** What one input (the glass, or the feeder) offers. */
    data class InputCaps(
        val colorModes: List<String> = emptyList(),
        val formats: List<String> = emptyList(),
        val resolutions: List<Int> = emptyList(),
        /** In 300ths of an inch; 0 when the scanner didn't say. */
        val maxWidth: Int = 0,
        val maxHeight: Int = 0
    ) {
        val isEmpty get() = colorModes.isEmpty() && formats.isEmpty() && resolutions.isEmpty() && maxWidth == 0
    }

    data class Capabilities(
        val version: String = "",
        val makeAndModel: String = "",
        val uuid: String = "",
        val platen: InputCaps? = null,
        val feeder: InputCaps? = null,
        val feederDuplex: Boolean = false
    ) {
        val sources: List<Source> get() = listOfNotNull(platen?.let { Source.PLATEN }, feeder?.let { Source.FEEDER })

        fun caps(source: Source): InputCaps? = if (source == Source.PLATEN) platen else feeder

        /** Which of 150/300/600 the source accepts (all three when it listed none). */
        fun resolutions(source: Source): List<Int> {
            val list = caps(source)?.resolutions.orEmpty()
            if (list.isEmpty()) return Escl.resolutions
            val offered = Escl.resolutions.filter { it in list }
            return offered.ifEmpty { listOf(closest(300, list)) }
        }

        /** Black & white is always offered: it falls back to grey when the scanner has no 1-bit mode. */
        fun colorModes(source: Source): List<ColorMode> {
            val list = caps(source)?.colorModes.orEmpty()
            if (list.isEmpty()) return ColorMode.entries
            return ColorMode.entries.filter { it.wire in list || it == ColorMode.BLACK_WHITE }
        }
    }

    fun closest(target: Int, values: List<Int>): Int = values.minByOrNull { kotlin.math.abs(it - target) } ?: target

    // ---- parsing ----

    /**
     * Parses with namespaces on, matching elements by local name; refuses DTDs (no entity
     * tricks). The whole document is checked, not just its start: a long comment first would
     * otherwise hide a DOCTYPE. Scanner XML is a few KB and never has one.
     */
    private fun parse(xml: ByteArray): Element? {
        val text = String(xml, Charsets.ISO_8859_1)
        if (text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<!ENTITY", ignoreCase = true)) return null
        return runCatching {
            val f = DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = true
            f.isExpandEntityReferences = false
            f.newDocumentBuilder().parse(ByteArrayInputStream(xml)).documentElement
        }.getOrNull()
    }

    private val Node.local: String get() = localName ?: nodeName.substringAfter(':')

    private fun Element.children(): List<Element> {
        val out = ArrayList<Element>()
        var n = firstChild
        while (n != null) {
            if (n is Element) out.add(n)
            n = n.nextSibling
        }
        return out
    }

    private fun Element.child(name: String): Element? = children().firstOrNull { it.local == name }

    /** Every descendant with local name [name], not looking inside elements named in [skip]. */
    private fun Element.find(name: String, skip: Set<String> = emptySet()): List<Element> {
        val out = ArrayList<Element>()
        fun walk(e: Element) {
            for (c in e.children()) {
                if (c.local in skip) continue
                if (c.local == name) out.add(c)
                walk(c)
            }
        }
        walk(this)
        return out
    }

    private fun Element.text(): String = textContent.orEmpty().trim()

    fun parseCapabilities(xml: ByteArray): Capabilities? {
        val root = parse(xml) ?: return null
        if (root.local != "ScannerCapabilities") return null
        val platen = root.child("Platen")?.let { p -> inputCaps(p.child("PlatenInputCaps") ?: p) }
        val adf = root.child("Adf")
        // The feeder's simplex caps describe it; the duplex block repeats them, sometimes smaller.
        val feeder = adf?.let { a -> inputCaps(a.child("AdfSimplexInputCaps") ?: a, skip = setOf("AdfDuplexInputCaps")) }
        val duplex = adf != null && (adf.child("AdfDuplexInputCaps") != null ||
            adf.find("AdfOption").any { it.text() == "Duplex" })
        val caps = Capabilities(
            version = root.child("Version")?.text().orEmpty(),
            makeAndModel = root.child("MakeAndModel")?.text().orEmpty(),
            uuid = root.child("UUID")?.text().orEmpty(),
            platen = platen?.takeUnless { it.isEmpty },
            feeder = feeder?.takeUnless { it.isEmpty },
            feederDuplex = duplex
        )
        if (caps.platen == null && caps.feeder == null && caps.makeAndModel.isEmpty() && caps.version.isEmpty()) return null
        return caps
    }

    private fun inputCaps(e: Element, skip: Set<String> = emptySet()): InputCaps {
        val modes = e.find("ColorMode", skip).map { it.text() }.filter { it.isNotEmpty() }.distinct()
        val formats = (e.find("DocumentFormat", skip) + e.find("DocumentFormatExt", skip))
            .map { it.text() }.filter { it.isNotEmpty() }.distinct()
        val res = LinkedHashSet<Int>()
        for (d in e.find("DiscreteResolution", skip)) {
            val x = d.child("XResolution")?.text()?.toIntOrNull() ?: 0
            val y = d.child("YResolution")?.text()?.toIntOrNull() ?: 0
            val r = if (x > 0) x else y
            if (r > 0) res.add(r)
        }
        // A range: offer the usual steps inside it.
        for (range in e.find("XResolutionRange", skip)) {
            val min = range.child("Min")?.text()?.toIntOrNull() ?: 0
            val max = range.child("Max")?.text()?.toIntOrNull() ?: continue
            resolutions.filter { it in min..max }.forEach { res.add(it) }
        }
        val maxW = e.find("MaxWidth", skip).mapNotNull { it.text().toIntOrNull() }.maxOrNull() ?: 0
        val maxH = e.find("MaxHeight", skip).mapNotNull { it.text().toIntOrNull() }.maxOrNull() ?: 0
        return InputCaps(modes, formats, res.toList(), maxW, maxH)
    }

    data class Status(
        /** Idle, Processing, Testing, Stopped or Down. */
        val state: String = "",
        /** ScannerAdfLoaded, ScannerAdfEmpty, ScannerAdfJam, ScannerAdfHatchOpen… ("" when not reported). */
        val adfState: String = ""
    ) {
        val isIdle get() = state.isEmpty() || state == "Idle"

        /** Why the scanner can't take a job now, in words; null when it can. */
        fun problem(source: Source): String? {
            when (state) {
                "Processing", "Testing" -> return "The scanner is busy. Try again in a moment."
                "Stopped", "Down" -> return "The scanner is stopped. Check the printer's screen."
            }
            if (source != Source.FEEDER) return null
            return when (adfState) {
                "ScannerAdfEmpty" -> "The feeder is empty. Put the pages in face up and try again."
                "ScannerAdfJam" -> "Paper is jammed in the feeder."
                "ScannerAdfHatchOpen" -> "The feeder cover is open."
                "ScannerAdfMispick" -> "The feeder didn't pick up the page. Straighten the stack and try again."
                else -> null
            }
        }
    }

    /** State and AdfState at the top level; a job list under Jobs repeats state words per job. */
    fun parseStatus(xml: ByteArray): Status? {
        val root = parse(xml) ?: return null
        if (root.local != "ScannerStatus") return null
        val state = root.find("State", skip = setOf("Jobs")).firstOrNull()?.text().orEmpty()
        val adf = root.find("AdfState", skip = setOf("Jobs")).firstOrNull()?.text().orEmpty()
        if (state.isEmpty() && adf.isEmpty()) return null
        return Status(state, adf)
    }

    // ---- scan settings ----

    data class Settings(
        val source: Source = Source.PLATEN,
        val color: ColorMode = ColorMode.COLOR,
        val resolution: Int = 300,
        val size: Size = Size.A4,
        /** Both sides of each sheet from the feeder, when it can. */
        val duplex: Boolean = false
    )

    /**
     * The ScanSettings document for [settings], fitted to [caps]: the region is clipped to the
     * source's largest, the resolution moved to one it lists, and the colour mode to one it has.
     * The scanner is asked for JPEG pages (PrintJet builds the PDF itself, so pages can be turned,
     * moved and removed first), or PDF when the source offers no JPEG. [forceMode] overrides the
     * colour mode, for the retry in grey when a 1-bit job is refused.
     */
    fun scanSettingsXml(settings: Settings, caps: Capabilities?, forceMode: String? = null): String {
        val input = caps?.caps(settings.source)
        var width = settings.size.width
        var height = settings.size.height
        if (input != null && input.maxWidth > 0) width = minOf(width, input.maxWidth)
        if (input != null && input.maxHeight > 0) height = minOf(height, input.maxHeight)
        val resolution = resolutionFor(settings.resolution, input)
        val mode = forceMode ?: wireColorMode(settings.color, input)
        val format = requestFormat(input)
        val version = caps?.version?.takeIf { it.isNotEmpty() } ?: "2.0"
        val duplex = settings.source == Source.FEEDER && settings.duplex && caps?.feederDuplex == true
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<scan:ScanSettings xmlns:scan=\"$SCAN_NS\" xmlns:pwg=\"$PWG_NS\">\n")
            append("  <pwg:Version>${escape(version)}</pwg:Version>\n")
            append("  <scan:Intent>${settings.color.intent}</scan:Intent>\n")
            append("  <pwg:ScanRegions>\n")
            append("    <pwg:ScanRegion>\n")
            append("      <pwg:ContentRegionUnits>escl:ThreeHundredthsOfInches</pwg:ContentRegionUnits>\n")
            append("      <pwg:Width>$width</pwg:Width>\n")
            append("      <pwg:Height>$height</pwg:Height>\n")
            append("      <pwg:XOffset>0</pwg:XOffset>\n")
            append("      <pwg:YOffset>0</pwg:YOffset>\n")
            append("    </pwg:ScanRegion>\n")
            append("  </pwg:ScanRegions>\n")
            append("  <pwg:InputSource>${settings.source.wire}</pwg:InputSource>\n")
            append("  <pwg:DocumentFormat>${escape(format)}</pwg:DocumentFormat>\n")
            // DocumentFormatExt arrived in eSCL 2.1; older scanners reject elements they don't know.
            if (versionAtLeast(version, 2, 1)) append("  <scan:DocumentFormatExt>${escape(format)}</scan:DocumentFormatExt>\n")
            if (duplex) append("  <scan:Duplex>true</scan:Duplex>\n")
            append("  <scan:ColorMode>${escape(mode)}</scan:ColorMode>\n")
            append("  <scan:XResolution>$resolution</scan:XResolution>\n")
            append("  <scan:YResolution>$resolution</scan:YResolution>\n")
            append("</scan:ScanSettings>\n")
        }
    }

    fun resolutionFor(wanted: Int, input: InputCaps?): Int {
        val list = input?.resolutions.orEmpty()
        return if (list.isEmpty() || wanted in list) wanted else closest(wanted, list)
    }

    /** Black & white needs a 1-bit mode; without one it is scanned in grey. */
    fun wireColorMode(color: ColorMode, input: InputCaps?): String {
        val modes = input?.colorModes.orEmpty()
        if (modes.isEmpty() || color.wire in modes) return color.wire
        return when (color) {
            ColorMode.BLACK_WHITE, ColorMode.GRAY -> if ("Grayscale8" in modes) "Grayscale8" else modes[0]
            ColorMode.COLOR -> if ("RGB24" in modes) "RGB24" else modes[0]
        }
    }

    /** JPEG when the source lists it (or lists nothing), else PDF, else the first it lists. */
    fun requestFormat(input: InputCaps?): String {
        val formats = input?.formats.orEmpty()
        return when {
            formats.isEmpty() || "image/jpeg" in formats -> "image/jpeg"
            "application/pdf" in formats -> "application/pdf"
            else -> formats[0]
        }
    }

    fun versionAtLeast(version: String, major: Int, minor: Int): Boolean {
        val parts = version.split('.').map { it.trim().toIntOrNull() ?: 0 }
        val a = parts.getOrElse(0) { 0 }
        val b = parts.getOrElse(1) { 0 }
        return a > major || (a == major && b >= minor)
    }

    fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /**
     * The job's address from the POST's Location header, on the scanner's own origin: some
     * scanners answer with an absolute URL naming another host or port (or "localhost"), which
     * the phone can't reach. [base] is the eSCL root, e.g. http://192.168.1.20/eSCL.
     */
    fun jobUrl(location: String, base: String): String? {
        val trimmed = location.trim()
        if (trimmed.isEmpty()) return null
        val path = runCatching { URI(trimmed) }.getOrNull()?.takeIf { it.scheme != null }?.rawPath
            ?: if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        val b = runCatching { URI(base) }.getOrNull() ?: return null
        val port = if (b.port > 0) ":${b.port}" else ""
        val host = b.host?.let { if (it.contains(':') && !it.startsWith("[")) "[$it]" else it } ?: return null
        return "${b.scheme}://$host$port${path.trimEnd('/')}"
    }
}
