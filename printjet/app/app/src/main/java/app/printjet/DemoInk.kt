package app.printjet

/** Ink levels for the demo printers, so the levels can be tried and screenshotted without a printer. */
object DemoInk {

    private val levels: Map<String, List<Marker>> = mapOf(
        "demo-HP LaserJet Pro M404n" to listOf(
            Marker("black cartridge", 64, listOf("#000000"), "toner-cartridge", lowMark = 15)
        ),
        "demo-EPSON XP-4100" to listOf(
            Marker("black ink", 72, listOf("#000000"), "ink-cartridge"),
            Marker("cyan ink", 45, listOf("#00FFFF"), "ink-cartridge"),
            Marker("magenta ink", 58, listOf("#FF00FF"), "ink-cartridge"),
            Marker("yellow ink", 8, listOf("#FFFF00"), "ink-cartridge")
        ),
        "demo-Canon PIXMA G3010" to listOf(
            Marker("black ink", null, listOf("#000000"), "ink", someLeft = true),
            Marker("color ink", null, listOf("#00FFFF#FF00FF#FFFF00").flatMap { Marker.splitColors(it) }, "ink", someLeft = true)
        )
    )

    /** What a demo printer "answers"; only the levels, the rest comes from its advertisement. */
    fun facts(p: DiscoveredPrinter): PrinterFacts? {
        val markers = levels[p.key] ?: return null
        return PrinterFacts(
            httpUrl = "", printerUri = "", name = null, model = null, state = null, reasons = null,
            formats = emptyList(), color = null, duplex = null, markers = markers
        )
    }
}
