package app.printjet

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.graphics.Bitmap
import android.net.Uri
import android.view.DragEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import app.printjet.ui.Dropped
import app.printjet.ui.FileDrop
import app.printjet.ui.PrintJetTheme
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Files dragged from another app (split screen, pop-up window) onto PrintJet. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w932dp-h704dp-xhdpi")
class FileDropTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val docx = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    @Test
    fun acceptsWhatPrintJetOpens() {
        assertTrue(FileDrop.accepts(listOf("image/jpeg")))
        assertTrue(FileDrop.accepts(listOf("application/pdf")))
        assertTrue(FileDrop.accepts(listOf("text/plain")))
        assertTrue(FileDrop.accepts(listOf(docx)))
        assertTrue(FileDrop.accepts(listOf("application/msword")))
        assertTrue(FileDrop.accepts(listOf("Image/PNG")))
        // My Files sometimes can't name the type: let the file's contents decide.
        assertTrue(FileDrop.accepts(listOf("application/octet-stream")))
        assertTrue(FileDrop.accepts(listOf("video/mp4", "image/jpeg")))
        assertFalse(FileDrop.accepts(listOf("video/mp4")))
        assertFalse(FileDrop.accepts(listOf("audio/mpeg", "application/zip")))
        assertFalse(FileDrop.accepts(emptyList()))
    }

    @Test
    fun readsFilesThenText() {
        val a = Uri.parse("content://media/external/images/1")
        val b = Uri.parse("content://media/external/images/2")
        fun read(mimes: List<String>, vararg items: Pair<Uri?, CharSequence?>) = FileDrop.read(mimes, items.toList(), ::ours)
        assertEquals(Dropped.Files(listOf(a, b), "image/jpeg"), read(listOf("image/jpeg"), a to null, b to null))
        // Mixed types: no hint, each file's own type counts.
        assertEquals(Dropped.Files(listOf(a, b), null), read(listOf("image/jpeg", "application/pdf"), a to null, b to null))
        assertEquals(Dropped.Files(listOf(a), docx), read(listOf(docx), a to null))
        // A text file is a file, but "text/plain" isn't a hint for it (the share path reads text from extras).
        assertEquals(Dropped.Files(listOf(a), null), read(listOf("text/plain"), a to "ignored"))
        assertEquals(Dropped.Text("Hello\nworld"), read(listOf("text/plain"), null to "Hello", null to "world"))
        assertEquals(Dropped.Empty, read(listOf("text/plain"), null to "  "))
        assertEquals(Dropped.Empty, FileDrop.read(emptyList(), emptyList(), ::ours))
    }

    /** Only other apps' content URIs are files; a web address is a link; the rest is refused. */
    @Test
    fun onlyOtherAppsFilesAreTaken() {
        val theirs = Uri.parse("content://com.sec.android.app.myfiles.FileProvider/doc.pdf")
        fun read(vararg items: Pair<Uri?, CharSequence?>) = FileDrop.read(listOf("application/pdf"), items.toList(), ::ours)
        // file:// would be read with PrintJet's own access: its private files, or /dev/zero.
        assertEquals(Dropped.Empty, read(Uri.parse("file:///data/data/app.printjet/files/scans/1.jpg") to null))
        assertEquals(Dropped.Empty, read(Uri.parse("file:///dev/zero") to null))
        // PrintJet's own providers.
        assertEquals(Dropped.Empty, read(Uri.parse("content://app.printjet.updates/updates/PrintJet.apk") to null))
        assertEquals(Dropped.Empty, read(Uri.parse("content://app.printjet/x") to null))
        // Android ignores a user id in front of the authority, so it is still PrintJet's.
        assertEquals(Dropped.Empty, read(Uri.parse("content://0@app.printjet.updates/shared/scan.pdf") to null))
        assertEquals(Dropped.Empty, read(Uri.parse("ftp://example.com/a.pdf") to null))
        // Mixed: only the other app's file.
        assertEquals(Dropped.Files(listOf(theirs), "application/pdf"), read(Uri.parse("file:///sdcard/a.pdf") to null, theirs to null))
        // A web address opens as a link (the Web page screen), as Chrome's share does.
        assertEquals(Dropped.Text("https://example.com/page"), read(Uri.parse("https://example.com/page") to null))
        assertEquals(Dropped.Text("http://example.com/"), read(Uri.parse("http://example.com/") to "http://example.com/"))
        // A file wins over a link in the same drop.
        assertEquals(Dropped.Files(listOf(theirs), "application/pdf"), read(Uri.parse("https://example.com/") to null, theirs to null))

        assertTrue(FileDrop.isOwn("app.printjet.updates", "app.printjet"))
        assertTrue(FileDrop.isOwn("app.printjet", "app.printjet"))
        assertTrue(FileDrop.isOwn("other;app.printjet.x", "app.printjet"))
        assertFalse(FileDrop.isOwn("app.printjetx.updates", "app.printjet"))
        assertFalse(FileDrop.isOwn("media", "app.printjet"))
    }

    private fun ours(authority: String) = FileDrop.isOwn(authority, "app.printjet")

    @Test
    fun afterCopyRunsOnceTheFilesAreCopied() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val model = AppModel(app)
        provider()
        var released = 0
        model.open(listOf(dropped(photo(app, "drop-a.png"))), "image/png", afterCopy = { released++ })
        waitFor { model.document.value is DocState.Ready }
        assertTrue(model.document.value is DocState.Ready)
        assertEquals(1, released)

        // Also when the file can't be read.
        released = 0
        model.open(listOf(Uri.parse("content://$AUTHORITY/missing.pdf")), "application/pdf", afterCopy = { released++ })
        waitFor { model.document.value is DocState.Failed }
        assertTrue(model.document.value is DocState.Failed)
        assertEquals(1, released)

        // And when another document replaced it before it was copied.
        released = 0
        model.open(listOf(dropped(photo(app, "drop-b.png"))), afterCopy = { released++ })
        model.open(listOf(dropped(photo(app, "drop-c.png"))))
        waitFor { model.document.value is DocState.Ready && released == 1 }
        assertEquals(1, released)
    }

    /** A drop on Home opens the file; a second drop on the print screen replaces it with new-document settings. */
    @Test
    fun droppingOnHomeAndOnThePrintScreen() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        model.choose(DemoPrinters.list[1])
        provider()
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PrintJetApp(model, checkUpdates = false)
                }
            }
        }
        rule.waitForIdle()
        val first = photo(app, "first.png")
        drag(DragEvent.ACTION_DRAG_STARTED, "image/png", null)
        drag(DragEvent.ACTION_DRAG_LOCATION, "image/png", null)
        rule.waitForIdle()
        rule.onNodeWithText("Drop to print").assertExists()
        shot("drop-home")
        drag(DragEvent.ACTION_DROP, "image/png", dropped(first))
        drag(DragEvent.ACTION_DRAG_ENDED, "image/png", null)
        waitFor { model.document.value is DocState.Ready }
        rule.waitForIdle()
        assertEquals("first", (model.document.value as DocState.Ready).doc.title)
        rule.onNodeWithText("Drop to print").assertDoesNotExist()

        // Copies are per document: a new one starts again at 1.
        model.update(model.settings.value.copy(copies = 3))
        val second = photo(app, "second.png")
        drag(DragEvent.ACTION_DRAG_STARTED, "image/png", null)
        drag(DragEvent.ACTION_DRAG_LOCATION, "image/png", null)
        rule.onNodeWithText("Drop to print").assertExists()
        drag(DragEvent.ACTION_DROP, "image/png", dropped(second))
        drag(DragEvent.ACTION_DRAG_ENDED, "image/png", null)
        waitFor { (model.document.value as? DocState.Ready)?.doc?.title == "second" }
        assertEquals("second", (model.document.value as DocState.Ready).doc.title)
        assertEquals(1, model.settings.value.copies)
    }

    /**
     * Another app can't make PrintJet open PrintJet's own files: a `file://` URI (read with
     * PrintJet's access) or one of PrintJet's own providers is refused. A web address dropped
     * from Chrome opens the Web page screen.
     */
    @Test
    fun privateFilesAreRefusedAndLinksOpenAsLinks() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val model = AppModel(app)
        rule.setContent { PrintJetTheme(darkTheme = false) { PrintJetApp(model, checkUpdates = false) } }
        rule.waitForIdle()
        val private = photo(app, "private.png")
        for (uri in listOf(
            Uri.fromFile(private),
            Uri.parse("file:///dev/zero"),
            Uri.parse("content://${app.packageName}.updates/updates/private.png")
        )) {
            drag(DragEvent.ACTION_DRAG_STARTED, "image/png", null)
            drag(DragEvent.ACTION_DRAG_LOCATION, "image/png", null)
            drag(DragEvent.ACTION_DROP, "image/png", uri)
            drag(DragEvent.ACTION_DRAG_ENDED, "image/png", null)
            repeat(10) { ShadowLooper.idleMainLooper(); Thread.sleep(20) }
            assertEquals("$uri isn't opened", null, model.document.value)
        }
        rule.onNodeWithText("Drop to print").assertDoesNotExist()

        drag(DragEvent.ACTION_DRAG_STARTED, "text/uri-list", null)
        drag(DragEvent.ACTION_DRAG_LOCATION, "text/uri-list", null)
        drag(DragEvent.ACTION_DROP, "text/uri-list", Uri.parse("https://example.com/menu"))
        drag(DragEvent.ACTION_DRAG_ENDED, "text/uri-list", null)
        // The Web page screen opens with the address, ready to preview.
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("https://example.com/menu", substring = true).fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithText("Preview").assertExists()
        assertEquals(null, model.document.value)
    }

    @Test
    fun aVideoIsNotTaken() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val model = AppModel(app)
        rule.setContent { PrintJetTheme(darkTheme = false) { PrintJetApp(model, checkUpdates = false) } }
        rule.waitForIdle()
        drag(DragEvent.ACTION_DRAG_STARTED, "video/mp4", null)
        rule.waitForIdle()
        rule.onNodeWithText("Drop to print").assertDoesNotExist()
        drag(DragEvent.ACTION_DRAG_ENDED, "video/mp4", null)
    }

    /** Sends a drag event to the Compose view, in the middle of the window, as Android does. */
    private fun drag(action: Int, mime: String, uri: Uri?) {
        val compose = composeView(rule.activity.window.decorView)
        val x = compose.width / 2f
        val y = compose.height / 2f
        val description = ClipDescription("file", arrayOf(mime))
        val clip = uri?.let { ClipData(description, ClipData.Item(it)) }
        val obtain = DragEvent::class.java.declaredMethods.first { it.name == "obtain" && it.parameterTypes.size == 11 }
        obtain.isAccessible = true
        val event = obtain.invoke(
            null, action, x, y, 0f, 0f, null,
            if (action == DragEvent.ACTION_DRAG_STARTED || action == DragEvent.ACTION_DROP) description else null,
            clip, null, null, action == DragEvent.ACTION_DROP
        ) as DragEvent
        rule.runOnUiThread { compose.dispatchDragEvent(event) }
        rule.waitForIdle()
    }

    private fun composeView(v: View): View = findCompose(v) ?: error("no Compose view")

    private fun findCompose(v: View): View? {
        if (v.javaClass.name.endsWith("AndroidComposeView")) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findCompose(v.getChildAt(i))?.let { return it }
        return null
    }

    /** The window as a PNG in $PRINTJET_SHOTS/fold, when that is set. */
    private fun shot(name: String) {
        val dir = System.getenv("PRINTJET_SHOTS")?.let { File(it, "fold") } ?: return
        val host = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(host.width.coerceAtLeast(1), host.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        host.draw(android.graphics.Canvas(bitmap))
        dir.mkdirs()
        FileOutputStream(File(dir, "$name.png")).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** [file] as another app hands it over: a content URI of its own provider. */
    private fun dropped(file: File): Uri {
        val dir = File(ApplicationProvider.getApplicationContext<Application>().cacheDir, "drops").apply { mkdirs() }
        file.copyTo(File(dir, file.name), overwrite = true)
        return Uri.parse("content://$AUTHORITY/${file.name}")
    }

    private fun provider() {
        org.robolectric.Robolectric.setupContentProvider(OtherAppsFiles::class.java, AUTHORITY)
    }

    private fun photo(app: Application, name: String): File {
        val f = File(app.cacheDir, name)
        val bmp = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFF1EA7C8.toInt())
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return f
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < end) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(50)
        }
    }
}

private const val AUTHORITY = "com.example.files"

/** Another app's FileProvider, as My Files or Gallery hand files out. */
class OtherAppsFiles : android.content.ContentProvider() {
    override fun onCreate() = true

    private fun file(uri: Uri) = File(File(context!!.cacheDir, "drops"), uri.lastPathSegment.orEmpty())

    override fun getType(uri: Uri): String? = when (uri.lastPathSegment?.substringAfterLast('.')) {
        "png" -> "image/png"
        "pdf" -> "application/pdf"
        else -> null
    }

    override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor {
        val f = file(uri)
        if (!f.exists()) throw java.io.FileNotFoundException(uri.toString())
        return android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?) =
        android.database.MatrixCursor(arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE)).apply {
            addRow(arrayOf<Any>(uri.lastPathSegment.orEmpty(), file(uri).length()))
        }

    override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = null
    override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
}
