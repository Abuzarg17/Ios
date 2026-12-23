package app.printjet.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.FilesModel
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.files.Reminder
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.robolectric.annotation.Config

/** The Files tab with made-up documents, for the tests of its parts. */
abstract class FilesTab {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    protected val app = ApplicationProvider.getApplicationContext<Application>()
    protected val library = Library.of(app)
    // Made here: AndroidX's own factory keeps the application of the first test in the process.
    protected val model by lazy {
        ViewModelProvider(rule.activity, viewModelFactory { initializer { FilesModel(app) } })[FilesModel::class.java]
    }
    protected var dark by mutableStateOf(false)
    protected var there by mutableStateOf(true)
    protected var scale by mutableStateOf(1f)
    protected val opened = mutableListOf<Pair<Tool, List<Uri>>>()

    protected fun pdf(name: String, vararg pages: String): File {
        PdfTools.init(app)
        return File(app.cacheDir, "$name.pdf").also { f ->
            PDDocument().use { d ->
                for (text in pages) PDPage().also(d::addPage).let { p ->
                    PDPageContentStream(d, p).use { c ->
                        c.beginText(); c.setFont(PDType1Font.HELVETICA_BOLD, 40f); c.newLineAtOffset(50f, 680f); c.showText(name); c.endText()
                        c.beginText(); c.setFont(PDType1Font.HELVETICA, 20f); c.newLineAtOffset(50f, 620f); c.showText(text); c.endText()
                    }
                }
                d.save(f)
            }
        }
    }

    protected fun picture(name: String) = File(app.cacheDir, "$name.png").also { f ->
        Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(90, 140, 90)) }.let { b -> f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    protected fun text(name: String, text: String = "Some words") = File(app.cacheDir, name).apply { writeText(text) }

    /** Made-up documents of every kind. */
    protected fun fill() = runBlocking {
        val bills = library.addFolder("Bills")
        library.add(pdf("Electricity", "The amount due for March"), folder = bills.id)
        library.add(pdf("Water", "Meter reading 4711"), folder = bills.id)
        library.add(picture("Meter"), folder = bills.id)
        library.addFolder("Private") { it.copy(lock = ItemLock("x", false)) }.let { library.add(text("Diary.txt"), folder = it.id) }
        library.addFolder("Empty")
        library.add(pdf("Rental agreement", "Between the owner and the tenant", "Rules of the house", "Signatures")) { it.copy(scanned = true, starred = true) }
        library.add(pdf("Manual", "How to use the machine", "Care of the machine"))
        library.add(picture("Garden"))
        library.add(text("Notes for the meeting on Monday.txt"))
        library.add(pdf("Passport copy", "Secret")) { it.copy(lock = ItemLock("x", false), reminder = Reminder(1)) }
        library.add(text("Budget.csv"))
        library.add(text("Photos.zip"))
    }

    protected fun show() {
        // Said once per phone, and what was binned last outlives a screen: neither belongs to a test.
        app.getSharedPreferences("printjet-doc-actions", 0).edit().putBoolean("explained", true).commit()
        binned.value = emptyList()
        val host = ToolHost({}, {}, open = { t, f -> opened += t to f }, show = { id -> model.show(id) })
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                PrintJetTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box {
                        if (there) FilesScreen(model, host) else RecentDocs(model, host) {}
                        BinNotes(model, Modifier.align(Alignment.BottomCenter))
                    } }
                }
            }
        }
        rule.until { (if (there) model.list.value else model.recent.value) != null }
        // And drawn: the list is made on another thread, and the screen takes it a moment later.
        if (there) rule.until { model.list.value!!.items.firstOrNull()?.let { shown(it.name) } != false }
        rule.waitForIdle()
    }

    protected fun shown(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    protected fun id(name: String) = library.docs.value.first { it.name == name }.id
    /** A chip of the filters: tiles have the same words. */
    protected fun chip(name: String) {
        val chip = hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
        // The row of chips comes with the next list, which is made on another thread.
        rule.until { rule.onAllNodes(chip).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(chip).performScrollTo().performClick()
    }
    protected fun tap(what: String) = rule.onNodeWithContentDescription(what).performClick()
    protected fun names() = library.tree.children(model.folder.value).map { it.name }

    /** What TalkBack offers for an item, besides a tap. */
    protected fun action(name: String, label: String) = rule.onNodeWithText(name).fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == label }.action()
}
