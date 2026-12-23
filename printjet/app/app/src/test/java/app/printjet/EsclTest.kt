package app.printjet

import app.printjet.scan.Escl
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** eSCL parsing and the ScanSettings builder, on HP-style samples (same files as the iPhone checks). */
class EsclTest {

    private fun sample(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("escl/$name")!!.use { it.readBytes() }

    @Test
    fun officejetWithTwoSidedFeeder() {
        val caps = Escl.parseCapabilities(sample("hp-officejet-adf-capabilities.xml"))!!
        assertEquals("2.63", caps.version)
        assertEquals("HP OfficeJet Pro 9010 series", caps.makeAndModel)
        assertEquals(listOf(Escl.Source.PLATEN, Escl.Source.FEEDER), caps.sources)
        assertTrue(caps.feederDuplex)

        val platen = caps.platen!!
        assertEquals(listOf("BlackAndWhite1", "Grayscale8", "RGB24"), platen.colorModes)
        assertTrue("image/jpeg" in platen.formats && "application/pdf" in platen.formats)
        assertEquals(listOf(75, 100, 200, 300, 600, 1200), platen.resolutions)
        assertEquals(2550, platen.maxWidth)
        assertEquals(3508, platen.maxHeight)

        // The simplex caps describe the feeder; the duplex block's smaller values are ignored.
        val feeder = caps.feeder!!
        assertEquals(listOf("Grayscale8", "RGB24"), feeder.colorModes)
        assertEquals(listOf(150, 300), feeder.resolutions)
        assertEquals(2550, feeder.maxWidth)
        assertEquals(4200, feeder.maxHeight)

        // No 150 on this glass (it lists 100 and 200), so 300 and 600 are offered.
        assertEquals(listOf(300, 600), caps.resolutions(Escl.Source.PLATEN))
        assertEquals(listOf(150, 300), caps.resolutions(Escl.Source.FEEDER))
        // Black & white stays on offer for the feeder; it is scanned in grey there.
        assertEquals(Escl.ColorMode.entries, caps.colorModes(Escl.Source.FEEDER))
    }

    @Test
    fun flatbedWithResolutionRange() {
        val caps = Escl.parseCapabilities(sample("hp-smarttank-flatbed-capabilities.xml"))!!
        assertEquals("2.0", caps.version)
        assertEquals(listOf(Escl.Source.PLATEN), caps.sources)
        assertNull(caps.feeder)
        assertFalse(caps.feederDuplex)
        assertEquals(listOf(150, 300, 600), caps.platen!!.resolutions)
        assertEquals(3510, caps.platen!!.maxHeight)
    }

    @Test
    fun status() {
        val empty = Escl.parseStatus(sample("status-adf-empty.xml"))!!
        assertEquals("Idle", empty.state)
        assertEquals("ScannerAdfEmpty", empty.adfState)
        assertTrue(empty.isIdle)
        assertNull(empty.problem(Escl.Source.PLATEN))
        assertTrue(empty.problem(Escl.Source.FEEDER)!!.contains("feeder is empty"))

        val busy = Escl.parseStatus(sample("status-processing.xml"))!!
        assertEquals("Processing", busy.state)
        assertTrue(busy.problem(Escl.Source.PLATEN)!!.contains("busy"))
    }

    @Test
    fun rejectsJunkAndDoctype() {
        assertNull(Escl.parseCapabilities("not xml".toByteArray()))
        assertNull(Escl.parseCapabilities("<html><body>Login</body></html>".toByteArray()))
        val evil = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]>
            <scan:ScannerCapabilities xmlns:scan="${Escl.SCAN_NS}"><pwg:Version xmlns:pwg="${Escl.PWG_NS}">&e;</pwg:Version></scan:ScannerCapabilities>"""
        assertNull(Escl.parseCapabilities(evil.toByteArray()))
        // A long comment first doesn't hide the DOCTYPE (the JVM's parser would read the file).
        val hidden = "<?xml version=\"1.0\"?><!--" + "x".repeat(4000) + "-->" + evil.substringAfter("?>")
        assertNull(Escl.parseCapabilities(hidden.toByteArray()))
    }

    private fun settingsElements(xml: String): Map<String, String> {
        val f = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val root = f.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray())).documentElement
        assertEquals("ScanSettings", root.localName)
        assertEquals(Escl.SCAN_NS, root.namespaceURI)
        val out = LinkedHashMap<String, String>()
        fun walk(e: Element) {
            val kids = (0 until e.childNodes.length).map { e.childNodes.item(it) }.filterIsInstance<Element>()
            if (kids.isEmpty()) out[e.localName] = e.textContent.trim()
            kids.forEach(::walk)
        }
        walk(root)
        return out
    }

    @Test
    fun settingsAreFittedToTheScanner() {
        val caps = Escl.parseCapabilities(sample("hp-officejet-adf-capabilities.xml"))!!
        val xml = Escl.scanSettingsXml(
            Escl.Settings(Escl.Source.PLATEN, Escl.ColorMode.COLOR, 300, Escl.Size.A4), caps
        )
        val e = settingsElements(xml)
        assertEquals("2.63", e["Version"])
        assertEquals("Photo", e["Intent"])
        assertEquals("escl:ThreeHundredthsOfInches", e["ContentRegionUnits"])
        assertEquals("2480", e["Width"])
        assertEquals("3508", e["Height"])
        assertEquals("Platen", e["InputSource"])
        assertEquals("image/jpeg", e["DocumentFormat"])
        assertEquals("image/jpeg", e["DocumentFormatExt"])
        assertEquals("RGB24", e["ColorMode"])
        assertEquals("300", e["XResolution"])
        assertEquals("300", e["YResolution"])
        assertNull(e["Duplex"])

        // Letter is wider than this glass's 2550? No: equal. Letter height fits too.
        val letter = settingsElements(Escl.scanSettingsXml(Escl.Settings(size = Escl.Size.LETTER), caps))
        assertEquals("2550", letter["Width"])
        assertEquals("3300", letter["Height"])

        // The feeder: 600 dpi becomes 300 (its nearest), B&W becomes grey, duplex is sent.
        val feeder = settingsElements(
            Escl.scanSettingsXml(Escl.Settings(Escl.Source.FEEDER, Escl.ColorMode.BLACK_WHITE, 600, Escl.Size.A4, duplex = true), caps)
        )
        assertEquals("Feeder", feeder["InputSource"])
        assertEquals("300", feeder["XResolution"])
        assertEquals("Grayscale8", feeder["ColorMode"])
        assertEquals("Document", feeder["Intent"])
        assertEquals("true", feeder["Duplex"])
    }

    @Test
    fun olderScannersGetNoFormatExt() {
        val caps = Escl.parseCapabilities(sample("hp-smarttank-flatbed-capabilities.xml"))!!
        val e = settingsElements(Escl.scanSettingsXml(Escl.Settings(size = Escl.Size.A4), caps))
        assertEquals("2.0", e["Version"])
        assertNull(e["DocumentFormatExt"])
        assertEquals("3508", e["Height"])
        // Without capabilities: defaults, still valid.
        val bare = settingsElements(Escl.scanSettingsXml(Escl.Settings(color = Escl.ColorMode.GRAY), null))
        assertEquals("Grayscale8", bare["ColorMode"])
        assertEquals("2.0", bare["Version"])
    }

    @Test
    fun formatAndModeFallbacks() {
        assertEquals("application/pdf", Escl.requestFormat(Escl.InputCaps(formats = listOf("application/pdf"))))
        assertEquals("image/jpeg", Escl.requestFormat(null))
        assertEquals("RGB24", Escl.wireColorMode(Escl.ColorMode.COLOR, Escl.InputCaps(colorModes = listOf("Grayscale8", "RGB24"))))
        assertEquals("Grayscale8", Escl.wireColorMode(Escl.ColorMode.COLOR, Escl.InputCaps(colorModes = listOf("Grayscale8"))))
        assertTrue(Escl.versionAtLeast("2.63", 2, 1))
        assertFalse(Escl.versionAtLeast("2.0", 2, 1))
        assertTrue(Escl.versionAtLeast("3", 2, 1))
    }

    @Test
    fun jobUrlKeepsTheScannersOrigin() {
        val base = "http://192.168.1.20:80/eSCL"
        assertEquals("http://192.168.1.20:80/eSCL/ScanJobs/abc", Escl.jobUrl("http://localhost:8080/eSCL/ScanJobs/abc", base))
        assertEquals("http://192.168.1.20:80/eSCL/ScanJobs/abc", Escl.jobUrl("/eSCL/ScanJobs/abc/", base))
        assertEquals("https://[fe80::1]:443/eSCL/ScanJobs/1", Escl.jobUrl("https://printer.local/eSCL/ScanJobs/1", "https://[fe80::1]:443/eSCL"))
        assertNull(Escl.jobUrl("  ", base))
        assertNotNull(Escl.jobUrl("eSCL/ScanJobs/x", base))
    }
}
