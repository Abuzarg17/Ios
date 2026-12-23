package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.net.Uri
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.printjet.docscan.DocScanModel
import app.printjet.passport.DemoPortrait
import app.printjet.passport.PassportViewModel
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanModel
import androidx.compose.ui.unit.dp
import app.printjet.ui.PrintJetTheme
import app.printjet.web.WebPageModel
import app.printjet.widget.ActionsWidgetContent
import app.printjet.widget.GlanceState
import app.printjet.widget.StatusWidgetContent
import app.printjet.widget.WidgetSnapshot
import java.io.File
import java.io.FileOutputStream
import org.junit.Rule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * Draws the real Compose screens at phone size and saves them as PNGs, so the UI can be
 * reviewed without a handset. Output: $PRINTJET_SHOTS, default /tmp/printjet-shots.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenPreviewTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @Test
    fun captureTheScreens() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PrintJetApp(model, checkUpdates = false)
                }
            }
        }
        settle()
        save("01-home")

        rule.onNodeWithText("Printers").performClick()
        settle()
        save("02-printers")
        rule.onNodeWithText("EPSON XP-4100 Series").performClick()
        settle()
        save("03-printer-details")
        rule.onNodeWithText("Use this printer").performClick()
        settle()

        val photos = listOf(
            samplePhoto(app, "beach.png", 1600, 1100, 0xFF1EA7C8.toInt(), 0xFFFFD27A.toInt()),
            samplePhoto(app, "hills.png", 1200, 1600, 0xFF7C4DFF.toInt(), 0xFFFF8A65.toInt()),
            samplePhoto(app, "city.png", 1600, 1000, 0xFF101A3A.toInt(), 0xFFE23D8C.toInt())
        )
        model.open(photos.map { Uri.fromFile(it) })
        waitFor { model.document.value is DocState.Ready }
        settle(rounds = 6)
        save("04-print")

        model.print(listOf(0, 1, 2))
        runPrintService(app)
        waitFor { model.job.value?.stage is JobStage.Sending }
        settle(rounds = 1)
        save("05-sending")
        waitFor { model.job.value?.stage is JobStage.Done }
        settle()
        save("06-sent")
        rule.onNodeWithText("Done").performClick()
        settle()

        rule.onNodeWithText("Activity").performClick()
        settle()
        save("07-activity")
        rule.onNodeWithText("Settings").performClick()
        settle()
        save("08-settings")
        rule.onNodeWithText("Home").performClick()
        settle()
        save("09-home-after")
        // The rest of Home, below the fold: the Scan tiles and the job just printed.
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Recent activity"))
        settle()
        save("54-home-scrolled")
    }

    /** Two of the same ink-tank printer: naming one, then the list and its details (no false 100%). */
    @Test
    fun captureNamedPrinters() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        FakeIppPrinter().use { server ->
            server.fullTanks = true
            server.operationsSupported = FakeIppPrinter.EVERYWHERE
            val model = AppModel(app)
            model.discovery.addByAddress("127.0.0.1:${server.printer().primary.port}")
            model.discovery.addByAddress("192.168.1.6")
            rule.setContent {
                PrintJetTheme(darkTheme = false) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        PrintJetApp(model, checkUpdates = false)
                    }
                }
            }
            settle()
            rule.onNodeWithText("Printers").performClick()
            settle()
            rule.onNodeWithText("127.0.0.1").performClick()
            waitFor { model.facts.value["127.0.0.1"] != null }
            settle()
            save("60-printer-details")
            // Edit name's box is typed into in PrinterNamesTest: here any
            // dialog with a text field, a bare Material one too, never becomes idle.
            rule.onNodeWithContentDescription("Edit name").assertExists()
            model.rename(model.printers.value.first { it.host == "127.0.0.1" }, "Home")
            settle()
            // The details stay open, under the new name; the tanks' "100%" isn't shown.
            assertEquals("Home", model.printers.value.first { it.host == "127.0.0.1" }.displayName)
            rule.onNodeWithText(InkTanks.NOTE).assertExists()
            rule.onAllNodesWithText("100%").assertCountEquals(0)
            save("61-named-printer")
            rule.onNodeWithText("Selected printer").assertExists()
        }
    }

    @Test
    fun captureDarkHome() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        val model = AppModel(app)
        model.setDemo(true)
        rule.setContent {
            PrintJetTheme(darkTheme = true) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PrintJetApp(model, checkUpdates = false)
                }
            }
        }
        settle()
        save("10-home-dark")
    }

    @Test
    fun capturePassport() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PrintJetApp(model, checkUpdates = false)
                }
            }
        }
        settle()
        tapHomeTile("Passport photo")
        settle()
        save("41-passport-empty")

        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[PassportViewModel::class.java]
        rule.runOnIdle { vm.loadDemo(DemoPortrait.draw(), DemoPortrait.FACE) }
        settlePassport { vm.checks.isNotEmpty() && vm.sheetPreview != null }
        save("42-passport-editor")

        rule.onNodeWithText("ADJUST LIGHTING").performScrollTo().performClick()
        settlePassport()
        rule.onNodeWithText("PHOTO CHECK").performScrollTo()
        settlePassport()
        // The sitter's hair and jacket are not the wall.
        rule.onNodeWithText("Background looks plain").assertExists()
        save("43-passport-check")

        // No ML Kit under Robolectric, so this is the flood-fill fallback with Edge sensitivity.
        rule.onNodeWithText("Remove background").performScrollTo().performClick()
        settlePassport { vm.removed && vm.busy == null }
        rule.onNodeWithContentDescription("Light blue").performClick()
        settlePassport()
        // The state after it: Restore original, the colour chosen and the Edge sensitivity slider.
        // (The demo's wall stays: its suit reaches the bottom corners, which throws off SnapForge's
        // edge average; on a phone the person model does this step.)
        rule.onNodeWithText("Restore original").assertExists()
        rule.onNodeWithText("Edge sensitivity").performScrollTo()
        settlePassport()
        save("44-passport-removed")

        rule.onNodeWithText("Start over").performScrollTo()
        settlePassport()
        save("45-passport-sheet")

        rule.onNodeWithText("Print sheet").performScrollTo().performClick()
        waitFor { model.document.value is DocState.Ready }
        settle(rounds = 6)
        // Real size: no Fit / Fill choice, a note instead.
        rule.onNodeWithText("Layout").assertDoesNotExist()
        // Fit / Fill now live under "Size and position", which the actual-size sheet doesn't offer.
        rule.onNodeWithText("Size and position").assertDoesNotExist()
        rule.onNodeWithText("Pages per sheet").assertDoesNotExist()
        // One picture with no back: always one side, so no Two-sided choice either.
        rule.onNodeWithText("Two-sided").assertDoesNotExist()
        rule.onNodeWithText("Prints at actual size", substring = true).assertExists()
        save("46-passport-print")
        // Its options: copies, colour, pages, the actual-size line, paper and quality.
        rule.onNodeWithText("Paper and quality").performScrollTo()
        settle()
        save("47-passport-print-options")
    }

    /**
     * The passport editor in a second size: the USA's 2 × 2 in, whose crown and chin guides follow
     * from its own eye line, auto-fitted to the demo sitter; then its photo check.
     */
    @Test
    fun capturePassportUsa() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PrintJetApp(model, checkUpdates = false)
                }
            }
        }
        settle()
        tapHomeTile("Passport photo")
        settle()
        // The size chosen from the menu, as a person would.
        rule.onNodeWithText("India — 35 × 45 mm (Passport Seva 630 × 810)").performScrollTo().performClick()
        settle()
        rule.onNodeWithText("USA — 2 × 2 in (51 × 51 mm)").performClick()
        settle()
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[PassportViewModel::class.java]
        rule.runOnIdle { vm.loadDemo(DemoPortrait.draw(), DemoPortrait.FACE) }
        settlePassport { vm.checks.isNotEmpty() && vm.sheetPreview != null }
        rule.onNodeWithText("Auto-fit the face", substring = true).performScrollTo()
        settlePassport()
        save("55-passport-usa")

        // The whole check in view: hair and jacket are not taken for the wall.
        rule.onNodeWithText("ADJUST LIGHTING").performScrollTo()
        settlePassport()
        rule.onNodeWithText("Background looks plain").assertExists()
        save("56-passport-usa-check")
    }

    /** The passport editor's debounced work runs on the main looper's clock and on Default. */
    private fun settlePassport(until: () -> Boolean = { true }) {
        val end = System.currentTimeMillis() + 15_000
        do {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
            rule.mainClock.advanceTimeBy(300)
            rule.waitForIdle()
            Thread.sleep(150)
        } while (!until() && System.currentTimeMillis() < end)
        settle(rounds = 2)
    }

    /** The print options (iPhone 0.2.0 parity) and two-sided by hand. */
    @Test
    fun capturePrintOptions() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        ManualDuplex.clear(app)
        val model = AppModel(app)
        model.setDemo(true)
        model.choose(DemoPrinters.list[1])
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PrintJetApp(model, checkUpdates = false)
                }
            }
        }
        val photos = listOf(
            samplePhoto(app, "o-beach.png", 1600, 1100, 0xFF1EA7C8.toInt(), 0xFFFFD27A.toInt()),
            samplePhoto(app, "o-hills.png", 1200, 1600, 0xFF7C4DFF.toInt(), 0xFFFF8A65.toInt()),
            samplePhoto(app, "o-city.png", 1600, 1000, 0xFF101A3A.toInt(), 0xFFE23D8C.toInt()),
            samplePhoto(app, "o-dusk.png", 1200, 1600, 0xFF0B3D2E.toInt(), 0xFFF2C14E.toInt()),
            samplePhoto(app, "o-sea.png", 1600, 1200, 0xFF0A4D8C.toInt(), 0xFF9AD0EC.toInt())
        )
        model.open(photos.map { Uri.fromFile(it) })
        waitFor { model.document.value is DocState.Ready }
        model.update(model.settings.value.copy(layout = Layout.UP2, sides = TwoSided.MANUAL, borderLines = true))
        settle(rounds = 6)
        save("31-print-2up")
        rule.onNodeWithText("Paper and quality").performScrollTo()
        settle()
        save("32-print-options")

        for ((row, name) in listOf(
            "Pages" to "33-sheet-pages",
            "Pages per sheet" to "34-sheet-layout",
            "Two-sided" to "35-sheet-two-sided",
            "Size and position" to "36-sheet-size",
            "Paper and quality" to "37-sheet-paper"
        )) {
            rule.onNodeWithText(row).performScrollTo().performClick()
            settle()
            if (row == "Pages") {
                rule.onNodeWithText("Choose pages").performClick()
                settle(rounds = 5)
            }
            save(name)
            rule.onNodeWithText("Done").performClick()
            settle()
        }

        model.print(Imposition.pages(5, PageChoice()))
        runPrintService(app)
        waitFor { model.job.value?.stage is JobStage.TurnOver }
        settle()
        save("38-turn-over")
        rule.onNodeWithText("Hide").performClick()
        settle()
        model.closeDocument()
        settle()
        save("39-home-side-2")
    }

    /** The Home Screen widgets, drawn by Glance into RemoteViews and inflated like a launcher would. */
    @Test
    fun captureWidgets() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val hp = Endpoint(Transport.IPP, "HP OfficeJet", "192.168.1.20", 631, mapOf("ty" to "HP OfficeJet Pro 9010"))
        val ready = WidgetSnapshot.forPrinter(DiscoveredPrinter("hp", listOf(hp)), WidgetSnapshot()).withFacts(
            PrinterFacts("", "", null, null, "Idle", null, emptyList(), true, true, markers = DemoInk.facts(DemoPrinters.list[1])!!.markers)
        )
        val printing = ready.copy(state = GlanceState.PRINTING, job = "Printing Holiday photos · 2/5", jobRunning = true)
        val laser = WidgetSnapshot.forPrinter(DiscoveredPrinter("lj", listOf(hp.copy(attributes = mapOf("ty" to "HP LaserJet Pro M404n")))), WidgetSnapshot())
            .withFacts(PrinterFacts("", "", null, null, "Idle", "media-empty-error", emptyList(), false, true,
                markers = listOf(Marker("black cartridge", 64, listOf("#000000"), "toner-cartridge"))))
        val none = WidgetSnapshot()
        for (night in listOf(false, true)) {
            val config = android.content.res.Configuration(app.resources.configuration)
            config.uiMode = (config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
            val ctx = app.createConfigurationContext(config)
            val d = ctx.resources.displayMetrics.density
            val sheet = Bitmap.createBitmap((411 * d).toInt(), (760 * d).toInt(), Bitmap.Config.ARGB_8888)
            val c = Canvas(sheet)
            c.drawColor(if (night) 0xFF20242C.toInt() else 0xFFB9C7DD.toInt())
            fun place(x: Int, y: Int, w: Int, h: Int, content: @androidx.compose.runtime.Composable () -> Unit) {
                val bmp = renderWidget(ctx, w, h, content)
                c.drawBitmap(bmp, x * d, y * d, null)
            }
            place(24, 24, 170, 170) { StatusWidgetContent(ready, ctx) }
            place(217, 24, 170, 170) { StatusWidgetContent(laser, ctx) }
            place(24, 218, 363, 170) { ActionsWidgetContent(printing, ctx) }
            place(24, 412, 363, 170) { ActionsWidgetContent(none, ctx) }
            place(24, 606, 170, 130) { StatusWidgetContent(none, ctx) }
            saveBitmap(sheet, if (night) "12-widgets-dark" else "11-widgets")
        }
    }

    /**
     * The widgets at their smallest sizes and with awkward printers: six inks (Epson EcoTank
     * photo models), levels the printer can't tell (-2), and a long name.
     */
    @Test
    fun captureWidgetSizes() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        fun printer(name: String) = DiscoveredPrinter(name, listOf(Endpoint(Transport.IPP, name, "192.168.1.30", 631, mapOf("ty" to name))))
        fun snap(name: String, markers: List<Marker>, reasons: String? = null) =
            WidgetSnapshot.forPrinter(printer(name), WidgetSnapshot())
                .withFacts(PrinterFacts("", "", null, null, "Idle", reasons, emptyList(), true, true, markers = markers))
        val six = snap(
            "EPSON ET-8550 Series", listOf(
                Marker("Black(BK)", 55, listOf("#000000"), "ink"),
                Marker("Photo Black(PB)", 40, listOf("#000000"), "ink"),
                Marker("Cyan(C)", 62, listOf("#00FFFF"), "ink"),
                Marker("Magenta(M)", 9, listOf("#FF00FF"), "ink"),
                Marker("Yellow(Y)", 71, listOf("#FFFF00"), "ink"),
                Marker("Gray(GY)", 100, listOf("#808080"), "ink")
            )
        )
        val unknown = snap(
            "Brother DCP-J1050DW with a very long name", listOf(
                Marker("black ink", null, listOf("#000000"), "ink-cartridge"),
                Marker("cyan ink", null, listOf("#00FFFF"), "ink-cartridge"),
                Marker("magenta ink", null, listOf("#FF00FF"), "ink-cartridge"),
                Marker("yellow ink", null, listOf("#FFFF00"), "ink-cartridge")
            ), reasons = "media-empty-error"
        )
        val d = app.resources.displayMetrics.density
        val sheet = Bitmap.createBitmap((411 * d).toInt(), (560 * d).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(0xFFB9C7DD.toInt())
        fun place(x: Int, y: Int, w: Int, h: Int, content: @androidx.compose.runtime.Composable () -> Unit) {
            c.drawBitmap(renderWidget(app, w, h, content), x * d, y * d, null)
        }
        // The provider's minimum (110dp) and a common 2×2 cell on a 5-column grid.
        place(16, 16, 110, 110) { StatusWidgetContent(six, app) }
        place(142, 16, 110, 110) { StatusWidgetContent(unknown, app) }
        place(268, 16, 130, 140) { StatusWidgetContent(six, app) }
        place(16, 176, 250, 110) { ActionsWidgetContent(six, app) }
        place(16, 302, 250, 110) { ActionsWidgetContent(unknown, app) }
        place(16, 428, 380, 120) { ActionsWidgetContent(six.copy(job = "Printing a document with a long name.pdf", jobRunning = true), app) }
        saveBitmap(sheet, "13-widgets-sizes")
    }

    @OptIn(androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi::class)
    private fun renderWidget(ctx: android.content.Context, wDp: Int, hDp: Int, content: @androidx.compose.runtime.Composable () -> Unit): Bitmap {
        val result = kotlinx.coroutines.runBlocking {
            androidx.glance.appwidget.GlanceRemoteViews().compose(ctx, androidx.compose.ui.unit.DpSize(wDp.dp, hDp.dp)) { content() }
        }
        val parent = android.widget.FrameLayout(ctx)
        val view = result.remoteViews.apply(ctx, parent)
        val d = ctx.resources.displayMetrics.density
        val w = (wDp * d).toInt()
        val h = (hDp * d).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    private fun saveBitmap(bitmap: Bitmap, name: String) {
        val dir = File(System.getenv("PRINTJET_SHOTS") ?: "/tmp/printjet-shots")
        dir.mkdirs()
        FileOutputStream(File(dir, "$name.png")).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("saved $name ${bitmap.width}x${bitmap.height}")
    }

    /** Scan, Copy, Scan document and Web page, with sample pages. */
    @Test
    fun captureScanScreens() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        app.getSharedPreferences("printjet-scan", 0).edit().clear().commit()
        app.getSharedPreferences("printjet-docscan", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PrintJetApp(model, checkUpdates = false)
                }
            }
        }
        settle()
        val vms = androidx.lifecycle.ViewModelProvider(rule.activity)
        val scan = vms[ScanModel::class.java]
        val doc = vms[DocScanModel::class.java]
        val web = vms[WebPageModel::class.java]

        scan.pages.clear()
        listOf("Lease agreement", "Schedule A", "Signatures").forEach { title ->
            val f = scan.pages.newFile()
            FileOutputStream(f).use { samplePage(title, shadow = false).compress(Bitmap.CompressFormat.JPEG, 85, it) }
            ScanImaging.addPicture(scan.pages, f, 150)
        }
        tapHomeTile("Printer scan")
        settleThumbnails()
        save("48-scan")
        rule.onNodeWithContentDescription("Page 2").performClick()
        settleThumbnails()
        save("49-scan-page")
        ShadowDialog.getLatestDialog()?.dismiss()
        settle()
        rule.onNodeWithContentDescription("Back").performClick()
        settle()

        tapHomeTile("Copy")
        settle()
        save("50-copy")
        rule.onNodeWithContentDescription("Back").performClick()
        settle()

        doc.pages.clear()
        listOf("Invoice 2041", "Terms").forEach { title ->
            val f = doc.pages.newFile()
            FileOutputStream(f).use { samplePage(title, shadow = true).compress(Bitmap.CompressFormat.JPEG, 85, it) }
            ScanImaging.addPicture(doc.pages, f, 0)
        }
        tapHomeTile("Scan document")
        settleThumbnails()
        save("51-docscan")
        rule.onNodeWithText("Colour").performClick()
        settleThumbnails()
        save("52-docscan-colour")
        rule.onNodeWithContentDescription("Close Colour").performClick()
        settle()
        rule.onNodeWithContentDescription("Back").performClick()
        settle()

        web.address = "en.wikipedia.org/wiki/Printer_(computing)"
        tapHomeTile("Web page")
        settle()
        save("53-web")
    }

    /**
     * Lets the page pictures, decoded off the main thread, replace their spinners: on a slow run
     * a fixed wait sometimes caught the first page still loading.
     */
    private fun settleThumbnails() {
        val spinner = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        val end = System.currentTimeMillis() + 15_000
        do settle(rounds = 2) while (rule.onAllNodes(spinner).fetchSemanticsNodes().isNotEmpty() && System.currentTimeMillis() < end)
        settle(rounds = 2)
    }

    /** Taps a tile on Home, scrolling the list to it first: the Scan tiles are below the fold. */
    private fun tapHomeTile(text: String) {
        rule.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        rule.onNodeWithText(text).performClick()
    }

    /** A made-up document page: a heading and lines of "text"; with [shadow], as a phone photo in poor light. */
    private fun samplePage(title: String, shadow: Boolean): Bitmap {
        val w = 1240
        val h = 1754
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (shadow) {
            p.shader = LinearGradient(0f, 0f, w * 0.4f, h.toFloat(), 0xFFF1ECE0.toInt(), 0xFF8A8478.toInt(), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            p.shader = null
        } else {
            c.drawColor(0xFFFFFFFF.toInt())
        }
        p.color = 0xFF1B1B1F.toInt()
        p.textSize = 64f
        p.isFakeBoldText = true
        c.drawText(title, 110f, 200f, p)
        p.isFakeBoldText = false
        p.textSize = 30f
        val words = "The tenant agrees to pay the rent on the first day of each month and to keep the rooms clean and in good repair".split(' ')
        var y = 300f
        var line = 0
        while (y < h - 160) {
            val text = (0 until 9).joinToString(" ") { words[(line * 7 + it) % words.size] }
            c.drawText(text, 110f, y, p)
            y += if (line % 6 == 5) 90f else 46f
            line++
        }
        return bmp
    }

    /** Robolectric records startForegroundService() without running it; run the job's service. */
    private fun runPrintService(app: Application) {
        val intent = org.robolectric.Shadows.shadowOf(app).nextStartedService
        org.robolectric.Robolectric.buildService(PrintJobService::class.java, intent).create().startCommand(0, 1)
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < end) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(50)
        }
    }

    /** Lets background rendering finish and the UI catch up. */
    private fun settle(rounds: Int = 3) {
        repeat(rounds) {
            rule.mainClock.advanceTimeBy(700)
            rule.waitForIdle()
            Thread.sleep(250)
            ShadowLooper.idleMainLooper()
        }
        rule.waitForIdle()
    }

    /** A made-up landscape: gradient sky, a sun and two hills. */
    private fun samplePhoto(app: Application, name: String, w: Int, h: Int, sky: Int, glow: Int): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), sky, glow, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        p.color = 0xFFFFF3C4.toInt()
        c.drawCircle(w * 0.7f, h * 0.38f, minOf(w, h) * 0.12f, p)
        p.color = 0xFF0E2A3B.toInt()
        c.drawPath(Path().apply {
            moveTo(0f, h * 0.75f); quadTo(w * 0.3f, h * 0.5f, w * 0.6f, h * 0.72f); lineTo(w.toFloat(), h * 0.66f)
            lineTo(w.toFloat(), h.toFloat()); lineTo(0f, h.toFloat()); close()
        }, p)
        p.color = 0xFF06131D.toInt()
        c.drawPath(Path().apply {
            moveTo(0f, h * 0.88f); quadTo(w * 0.5f, h * 0.74f, w.toFloat(), h * 0.86f)
            lineTo(w.toFloat(), h.toFloat()); lineTo(0f, h.toFloat()); close()
        }, p)
        val f = File(app.cacheDir, name)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return f
    }

    private fun save(name: String) {
        val host = rule.activity.window.decorView
        rule.waitForIdle()
        val width = host.width.takeIf { it > 0 } ?: 1080
        val height = host.height.takeIf { it > 0 } ?: 2340
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        host.draw(canvas)
        val dialog = ShadowDialog.getLatestDialog()
        val sheet = dialog?.window?.decorView
        if (dialog?.isShowing == true && sheet != null) {
            if (sheet.width == 0 || sheet.height == 0) {
                val w = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
                val h = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
                sheet.measure(w, h)
                sheet.layout(0, 0, width, height)
            }
            sheet.draw(canvas)
        }
        val dir = File(System.getenv("PRINTJET_SHOTS") ?: "/tmp/printjet-shots")
        dir.mkdirs()
        FileOutputStream(File(dir, "$name.png")).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("saved $name ${bitmap.width}x${bitmap.height}")
    }

    /**
     * Cancel print on the job screen, on a printer on 127.0.0.1 that stops reading the upload
     * part-way: the button while sending, the question, and "Print cancelled".
     */
    @Test
    fun captureCancelPrint() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PrintJetApp(model, checkUpdates = false)
                }
            }
        }
        // Grain doesn't compress, so the page is a big upload that the printer can stop half-way.
        val grain = File(app.cacheDir, "Holiday.png").also { f ->
            val random = java.util.Random(7)
            val bmp = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
            bmp.setPixels(IntArray(1200 * 1600) { 0xFF000000.toInt() or random.nextInt(0x1000000) }, 0, 1200, 0, 0, 1200, 1600)
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        model.open(listOf(Uri.fromFile(grain)))
        waitFor { model.document.value is DocState.Ready }
        settle()
        FakeIppPrinter().use { fake ->
            fake.operationsSupported = FakeIppPrinter.EVERYWHERE
            fake.stallAfter = 1 shl 20
            fake.stalled = java.util.concurrent.CountDownLatch(1)
            val doc = (model.document.value as DocState.Ready).doc
            PrintJobs.start(app, fake.printer("Office printer"), doc, listOf(0), PrintSettings())
            runPrintService(app)
            waitFor { fake.stalled!!.count == 0L }
            // Until the upload stops moving: the printer has stopped reading.
            var last = -1
            waitFor {
                Thread.sleep(300)
                val now = (model.job.value?.stage as? JobStage.Sending)?.percent ?: -1
                (now > 0 && now == last).also { last = now }
            }
            settle(rounds = 2)
            save("60-cancel-sending")

            rule.onNodeWithText("Cancel print").performClick()
            settle(rounds = 1)
            saveWithDialog("61-cancel-confirm")

            rule.onNode(
                androidx.compose.ui.test.hasText("Cancel print") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())
            ).performClick()
            waitFor { model.job.value?.stage is JobStage.Done }
            settle()
            save("62-print-cancelled")
        }
        PrintJobs.reset()
    }

    /** Like [save], with the dialog as a phone shows it: over a scrim, centred, 95% of the width. */
    private fun saveWithDialog(name: String) {
        val host = rule.activity.window.decorView
        rule.waitForIdle()
        val width = host.width.takeIf { it > 0 } ?: 1080
        val height = host.height.takeIf { it > 0 } ?: 2340
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        host.draw(canvas)
        canvas.drawColor(0x52000000)
        val dialog = ShadowDialog.getLatestDialog()!!.window!!.decorView
        dialog.measure(
            View.MeasureSpec.makeMeasureSpec((width * 0.95f).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST)
        )
        dialog.layout(0, 0, dialog.measuredWidth, dialog.measuredHeight)
        canvas.save()
        canvas.translate((width - dialog.measuredWidth) / 2f, (height - dialog.measuredHeight) / 2f)
        dialog.draw(canvas)
        canvas.restore()
        saveBitmap(bitmap, name)
    }

    /**
     * The page picker: the print screen with two of six photos unticked in the strip under the
     * preview (light, dark and with large text), and the See all grid (light and dark).
     */
    @Test
    fun capturePagePicker() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        model.choose(DemoPrinters.list[1])
        val dark = androidx.compose.runtime.mutableStateOf(false)
        val fontScale = androidx.compose.runtime.mutableFloatStateOf(1f)
        rule.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, fontScale.floatValue)
            ) {
                PrintJetTheme(darkTheme = dark.value) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        PrintJetApp(model, checkUpdates = false)
                    }
                }
            }
        }
        val photos = listOf(
            samplePhoto(app, "pp-harbour.png", 1600, 1100, 0xFF1EA7C8.toInt(), 0xFFFFD27A.toInt()),
            samplePhoto(app, "pp-meadow.png", 1600, 1100, 0xFF3F9B5A.toInt(), 0xFFF6E27F.toInt()),
            samplePhoto(app, "pp-tower.png", 1100, 1600, 0xFF7C4DFF.toInt(), 0xFFFF8A65.toInt()),
            samplePhoto(app, "pp-night.png", 1600, 1100, 0xFF101A3A.toInt(), 0xFFE23D8C.toInt()),
            samplePhoto(app, "pp-forest.png", 1600, 1100, 0xFF0B3D2E.toInt(), 0xFFF2C14E.toInt()),
            samplePhoto(app, "pp-bay.png", 1100, 1600, 0xFF0A4D8C.toInt(), 0xFF9AD0EC.toInt())
        )
        model.open(photos.map { Uri.fromFile(it) })
        waitFor { model.document.value is DocState.Ready }
        val doc = (model.document.value as DocState.Ready).doc
        model.choosePages(doc) { PagePicker.toggle(it, doc.pageCount, 1) }
        model.choosePages(doc) { PagePicker.toggle(it, doc.pageCount, 4) }
        settlePictures(model)
        save("70-print-page-strip")
        dark.value = true
        settlePictures(model)
        save("71-print-page-strip-dark")
        dark.value = false
        fontScale.floatValue = 1.6f
        settlePictures(model)
        save("72-print-page-strip-large-text")
        fontScale.floatValue = 1f
        settle()

        rule.onNodeWithText("See all photos larger").performScrollTo().performClick()
        settlePictures(model)
        save("73-see-all-photos")
        dark.value = true
        settlePictures(model)
        save("74-see-all-photos-dark")
        dark.value = false
        rule.onNodeWithText("Done").performClick()
        settle()

        // The Pages sheet's Choose pages, ticked the same.
        rule.onNodeWithText("Pages").performScrollTo().performClick()
        settlePictures(model)
        save("75-sheet-choose-pages")
    }

    /** Waits until the preview and the page pictures on screen are drawn. */
    private fun settlePictures(model: AppModel) {
        val spinner = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        val end = System.currentTimeMillis() + 15_000
        var last = -1
        do {
            settle(rounds = 2)
            val now = model.thumbnails.size
            val done = now == last && rule.onAllNodes(spinner).fetchSemanticsNodes().isEmpty()
            last = now
        } while (!done && System.currentTimeMillis() < end)
        settle(rounds = 2)
    }

    /**
     * Settings → Appearance (light, dark, 200 % text, wallpaper colours) and what it does: Home
     * in Green, the print screen and the printer sheet dark in Orange, the widgets in Green.
     * Drawn under [PrintJetRoot], which reads the stored choice like MainActivity; the choice is
     * cleared before and after, so no other capture sees it.
     */
    @Test
    fun captureAppearance() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        AppearanceStore.clear(app)
        PrintJobs.reset()
        try {
            val model = AppModel(app)
            model.setDemo(true)
            model.choose(DemoPrinters.list[1])
            val fontScale = androidx.compose.runtime.mutableFloatStateOf(1f)
            rule.setContent {
                val density = androidx.compose.ui.platform.LocalDensity.current
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, fontScale.floatValue)
                ) {
                    PrintJetRoot(model, checkUpdates = false)
                }
            }
            settle()
            rule.onNodeWithText("Settings").performClick()
            settle()
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Accent colour"))
            settle()
            save("80-settings-appearance")

            // Through the screen, as a person would: Dark, then Teal.
            rule.onNodeWithText("Dark").performClick()
            rule.onNodeWithContentDescription("Teal").performClick()
            settle()
            save("81-settings-appearance-dark")

            fontScale.floatValue = 2f
            settle()
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Wallpaper colours"))
            settle()
            save("82-settings-appearance-large-text")
            fontScale.floatValue = 1f
            settle()

            // Wallpaper colours: Robolectric's stand-in system palette, not a real wallpaper.
            model.setAppearance(Appearance(wallpaper = true))
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Accent colour"))
            settle()
            save("83-settings-wallpaper-colours")

            model.setAppearance(Appearance(accent = Accent.GREEN))
            rule.onNodeWithText("Home").performClick()
            settle()
            save("84-home-green")

            model.setAppearance(Appearance(mode = ThemeMode.DARK, accent = Accent.ORANGE))
            val photos = listOf(
                samplePhoto(app, "ap-beach.png", 1600, 1100, 0xFF1EA7C8.toInt(), 0xFFFFD27A.toInt()),
                samplePhoto(app, "ap-hills.png", 1200, 1600, 0xFF7C4DFF.toInt(), 0xFFFF8A65.toInt()),
                samplePhoto(app, "ap-city.png", 1600, 1000, 0xFF101A3A.toInt(), 0xFFE23D8C.toInt())
            )
            model.open(photos.map { Uri.fromFile(it) })
            waitFor { model.document.value is DocState.Ready }
            settlePictures(model)
            save("85-print-dark-orange")
            rule.onNodeWithContentDescription("Change printer").performClick()
            settle()
            save("86-printer-sheet-dark-orange")
        } finally {
            AppearanceStore.clear(app)
        }
    }

    /**
     * A second document after the first was set to photo paper, 9 per sheet and two-sided by
     * hand on Letter, best quality, black & white: it opens one-sided, one per sheet on plain
     * paper, still Letter, Best and black & white. Then the full-screen viewer (fitted and
     * zoomed) and the compact Paper and quality sheet with its paper menu, light and dark.
     */
    @Test
    fun captureViewerAndNewDocument() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        ManualDuplex.clear(app)
        val model = AppModel(app)
        model.setDemo(true)
        model.choose(DemoPrinters.list[1])
        val dark = androidx.compose.runtime.mutableStateOf(false)
        rule.setContent {
            PrintJetTheme(darkTheme = dark.value) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PrintJetApp(model, checkUpdates = false)
                }
            }
        }
        val first = listOf(
            samplePhoto(app, "v-beach.png", 1600, 1100, 0xFF1EA7C8.toInt(), 0xFFFFD27A.toInt()),
            samplePhoto(app, "v-hills.png", 1200, 1600, 0xFF7C4DFF.toInt(), 0xFFFF8A65.toInt())
        )
        model.open(first.map { Uri.fromFile(it) })
        waitFor { model.document.value is DocState.Ready }
        model.update(
            model.settings.value.copy(
                paper = Paper.LETTER, paperType = PaperType.PHOTO, layout = Layout.UP9, sides = TwoSided.MANUAL,
                quality = Quality.BEST, color = false, copies = 2
            )
        )
        settlePictures(model)
        save("90-print-first-document")

        val second = listOf(
            samplePhoto(app, "v-city.png", 1600, 1000, 0xFF101A3A.toInt(), 0xFFE23D8C.toInt()),
            samplePhoto(app, "v-dusk.png", 1200, 1600, 0xFF0B3D2E.toInt(), 0xFFF2C14E.toInt()),
            samplePhoto(app, "v-sea.png", 1600, 1200, 0xFF0A4D8C.toInt(), 0xFF9AD0EC.toInt())
        )
        val firstDoc = (model.document.value as DocState.Ready).doc
        model.open(second.map { Uri.fromFile(it) })
        waitFor { (model.document.value as? DocState.Ready)?.doc.let { it != null && it !== firstDoc } }
        settlePictures(model)
        save("91-print-second-document")
        rule.onNodeWithText("Paper and quality").performScrollTo()
        settle()
        save("92-print-second-document-options")
        dark.value = true
        scrollPrintScreenToTop()
        settlePictures(model)
        save("93-print-second-document-dark")
        dark.value = false
        settle()

        rule.onNodeWithText("Paper and quality").performScrollTo().performClick()
        settle()
        saveWindows("94-sheet-paper-compact")
        rule.onNodeWithText("Paper size").performClick()
        settle()
        saveWindows("95-sheet-paper-menu")
        rule.onNodeWithText("Legal").performClick()
        settle()
        dark.value = true
        settle()
        saveWindows("96-sheet-paper-compact-dark")
        rule.onNodeWithText("Paper size").performClick()
        settle()
        saveWindows("97-sheet-paper-menu-dark")
        rule.onNodeWithText("Letter").performClick()
        settle()
        rule.onNodeWithText("Done").performClick()
        dark.value = false
        settle()

        // The other sheets made short with menus.
        rule.onNodeWithText("Pages per sheet").performScrollTo().performClick()
        settle()
        saveWindows("102-sheet-layout-compact")
        rule.onNodeWithText("Layout").performClick()
        settle()
        saveWindows("103-sheet-layout-menu")
        rule.onNodeWithText("Poster on 2×2 sheets").performClick()
        settle()
        saveWindows("104-sheet-layout-poster")
        rule.onNodeWithText("Layout").performClick()
        settle()
        rule.onNodeWithText("One page per sheet").performClick()
        settle()
        rule.onNodeWithText("Done").performClick()
        settle()
        rule.onNodeWithText("Size and position").performScrollTo().performClick()
        settle()
        saveWindows("105-sheet-size-compact")
        rule.onNodeWithText("Scaling").performClick()
        settle()
        saveWindows("106-sheet-size-scaling-menu")
        rule.onNodeWithText("Crop to fill").performClick()
        settle()
        rule.onNodeWithText("Done").performClick()
        settle()
        rule.onNodeWithText("Two-sided").performScrollTo().performClick()
        settle()
        saveWindows("107-sheet-two-sided")
        rule.onNodeWithText("Done").performClick()
        settle()

        scrollPrintScreenToTop()
        settle()
        rule.onNodeWithContentDescription("Sheet 1").performClick()
        settleViewer()
        saveWindows("98-viewer")
        rule.onNodeWithTag("sheet-viewer").performTouchInput { swipeLeft() }
        settleViewer()
        rule.onNodeWithTag("sheet-viewer").performTouchInput { doubleClick(center + androidx.compose.ui.geometry.Offset(60f, -260f)) }
        settleViewer()
        saveWindows("99-viewer-zoomed")
        dark.value = true
        settleViewer()
        saveWindows("100-viewer-zoomed-dark-theme")
        rule.onNodeWithTag("sheet-viewer").performTouchInput { doubleClick(center) }
        settleViewer()
        saveWindows("101-viewer-dark-theme")
    }

    /** Back to the preview at the top of the print screen (a swipe on the options below it). */
    private fun scrollPrintScreenToTop() {
        rule.onNode(
            hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
                androidx.compose.ui.test.hasAnyDescendant(hasText("Copies"))
        ).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, -100_000f) }
        settle()
    }

    /** Lets the viewer's quick and then sharp pictures be drawn. */
    private fun settleViewer() {
        val spinner = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        val end = System.currentTimeMillis() + 20_000
        do settle(rounds = 2) while (rule.onAllNodes(spinner).fetchSemanticsNodes().isNotEmpty() && System.currentTimeMillis() < end)
        // The sharp picture follows the quick one.
        settle(rounds = 4)
    }

    /**
     * Every window on screen drawn in order, at its place: the activity, a dialog (the viewer,
     * a bottom sheet) and a popup (a dropdown menu) above it.
     */
    private fun saveWindows(name: String) {
        rule.waitForIdle()
        val host = rule.activity.window.decorView
        val width = host.width.takeIf { it > 0 } ?: 1080
        val height = host.height.takeIf { it > 0 } ?: 2340
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        @Suppress("UNCHECKED_CAST")
        val views = (global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<View>).toList()
        @Suppress("UNCHECKED_CAST")
        val params = (global.getDeclaredField("mParams").apply { isAccessible = true }.get(instance) as List<android.view.WindowManager.LayoutParams>).toList()
        for ((view, p) in views.zip(params)) {
            if (view.visibility != View.VISIBLE) continue
            if (view.width == 0 || view.height == 0) {
                val full = p.width == android.view.WindowManager.LayoutParams.MATCH_PARENT
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(width, if (full) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(height, if (p.height == android.view.WindowManager.LayoutParams.MATCH_PARENT) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST)
                )
                view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            }
            canvas.save()
            if (view !== host && p.type != android.view.WindowManager.LayoutParams.TYPE_APPLICATION) {
                // A popup: placed by its own x and y.
                canvas.translate(p.x.toFloat(), p.y.toFloat())
            }
            if (p.flags and android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) canvas.drawColor(((p.dimAmount * 255).toInt() shl 24))
            view.draw(canvas)
            canvas.restore()
        }
        saveBitmap(bitmap, name)
    }

    /** The widgets in Green, light and dark (the launcher's dark theme, not the app's). */
    @Test
    fun captureWidgetsGreen() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val hp = Endpoint(Transport.IPP, "HP OfficeJet", "192.168.1.20", 631, mapOf("ty" to "HP OfficeJet Pro 9010"))
        val ready = WidgetSnapshot.forPrinter(DiscoveredPrinter("hp", listOf(hp)), WidgetSnapshot()).withFacts(
            PrinterFacts("", "", null, null, "Idle", null, emptyList(), true, true, markers = DemoInk.facts(DemoPrinters.list[1])!!.markers)
        )
        val printing = ready.copy(state = GlanceState.PRINTING, job = "Printing Holiday photos · 2/5", jobRunning = true)
        val green = app.printjet.widget.WidgetAccent.of(Appearance(accent = Accent.GREEN))
        for (night in listOf(false, true)) {
            val config = android.content.res.Configuration(application.resources.configuration)
            config.uiMode = (config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
            val ctx = application.createConfigurationContext(config)
            val d = ctx.resources.displayMetrics.density
            val sheet = Bitmap.createBitmap((411 * d).toInt(), (410 * d).toInt(), Bitmap.Config.ARGB_8888)
            val c = Canvas(sheet)
            c.drawColor(if (night) 0xFF20242C.toInt() else 0xFFB9C7DD.toInt())
            fun place(x: Int, y: Int, w: Int, h: Int, content: @androidx.compose.runtime.Composable () -> Unit) {
                val bmp = renderWidget(ctx, w, h) {
                    androidx.compose.runtime.CompositionLocalProvider(app.printjet.widget.LocalWidgetAccent provides green) { content() }
                }
                c.drawBitmap(bmp, x * d, y * d, null)
            }
            place(24, 24, 170, 170) { StatusWidgetContent(printing, ctx) }
            place(217, 24, 170, 170) { StatusWidgetContent(ready, ctx) }
            place(24, 218, 363, 170) { ActionsWidgetContent(printing, ctx) }
            saveBitmap(sheet, if (night) "88-widgets-green-dark" else "87-widgets-green")
        }
    }
}
