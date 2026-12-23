package app.printjet.imports

import android.app.Application
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.BuildConfig
import app.printjet.MainActivity
import app.printjet.scan.ScanFiles
import app.printjet.ui.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What other apps can send, and which of PrintJet's entries they show for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IncomingTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val a = Uri.parse("content://org.example/a.pdf")
    private val b = Uri.parse("content://org.example/b.pdf")

    /** The entries for [intent] with their labels; one intent filter's own label only shows on a phone. */
    private fun offers(intent: Intent): Map<Entry, String> = app.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        .filter { it.activityInfo.packageName == app.packageName }
        .associate { r -> Entry.entries.first { it.className == r.activityInfo.name } to r.loadLabel(app.packageManager).toString() }

    private fun send(type: String) = offers(Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, a))
    private fun view(type: String) = offers(Intent(Intent.ACTION_VIEW).setDataAndType(a, type))
    private fun edit(type: String) = offers(Intent(Intent.ACTION_EDIT).setDataAndType(a, type))

    private val ai = if (BuildConfig.ANTHROPIC_KEY.isEmpty()) emptySet() else setOf(Entry.ASK)

    @Test
    fun theShareMenuOffersWhatFitsTheFile() {
        val pdf = send("application/pdf")
        assertEquals(setOf(Entry.PRINT, Entry.SAVE, Entry.SIGN, Entry.TEXT, Entry.EDIT) + ai, pdf.keys)
        assertEquals(listOf("Save in PrintJet", "Sign", "Get text", "Edit PDF"), listOf(Entry.SAVE, Entry.SIGN, Entry.TEXT, Entry.EDIT).map(pdf::getValue))
        val picture = send("image/jpeg")
        assertEquals(setOf(Entry.PRINT, Entry.SAVE, Entry.TEXT, Entry.EDIT) + ai, picture.keys)
        assertEquals(setOf(Entry.PRINT, Entry.SAVE, Entry.CONVERT), send("application/vnd.openxmlformats-officedocument.wordprocessingml.document").keys)
        // PrintJet can't print these, so only the ones that can do something show.
        assertEquals(setOf(Entry.SAVE, Entry.CONVERT), send("application/vnd.ms-excel").keys)
        assertEquals(setOf(Entry.SAVE), send("application/zip").keys)
        assertEquals(setOf(Entry.SAVE), send("audio/ogg").keys)
        // Convert has nothing for these.
        for (type in listOf("text/csv", "text/comma-separated-values", "application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.spreadsheet", "application/vnd.oasis.opendocument.presentation")) {
            assertTrue(type, Entry.CONVERT !in send(type) && Entry.CONVERT !in view(type))
            assertTrue("$type can be kept", Entry.SAVE in send(type) && Entry.SAVE in view(type))
        }
        assertTrue(Entry.SAVE in offers(Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")))
    }

    @Test
    fun openWithTakesEveryKindOfDocument() {
        for (type in listOf("application/pdf", "image/png", "text/plain", "application/msword")) {
            assertTrue("$type prints", Entry.PRINT in view(type))
            assertTrue("$type can be kept", Entry.SAVE in view(type))
        }
        for (type in listOf(
            "application/vnd.ms-excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "text/csv",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation", "application/zip", "application/vnd.rar", "application/x-7z-compressed"
        )) {
            assertTrue("$type can't be printed", Entry.PRINT !in view(type))
            assertTrue("$type can be kept", Entry.SAVE in view(type))
        }
    }

    @Test
    fun editInAnotherAppOffersWhatPrintJetCanDoWithTheFile() {
        for (type in listOf("application/pdf", "image/png")) assertEquals(type, setOf(Entry.EDIT), edit(type).keys)
        for (type in listOf(
            "application/msword", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint", "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        )) assertEquals(type, setOf(Entry.SAVE, Entry.CONVERT), edit(type).keys)
    }

    @Test
    fun otherAppsCanTakeFilesFromPrintJet() {
        val asked = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf")
        assertTrue(app.packageManager.queryIntentActivities(asked, PackageManager.MATCH_DEFAULT_ONLY).any { it.activityInfo.name == PickActivity::class.java.name })
    }

    @Test
    fun theEntryIsKnownByTheNameItWasStartedWith() {
        assertEquals(Entry.SIGN, Entry.of(Intent().setComponent(ComponentName(app.packageName, "app.printjet.imports.Sign"))))
        assertEquals(Tool.SIGN, Entry.SIGN.tool)
        assertEquals(Entry.PRINT, Entry.of(Intent(app, MainActivity::class.java)))
        assertEquals(Entry.PRINT, Entry.of(Intent(Intent.ACTION_SEND)))
        // Every entry is in the manifest (Ask only answers in builds with AI).
        val there = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS).activities!!.map { it.name }
        Entry.entries.forEach { assertTrue(it.className, it.className in there) }
    }

    @Test
    fun filesAreFoundWhereverTheSenderPutsThem() {
        fun files(i: Intent) = Incoming.filesOf(i)
        assertEquals(listOf(a), files(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, a)))
        assertEquals(listOf(a, b), files(Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(a, b))))
        assertEquals("a list with the action for one", listOf(a, b), files(Intent(Intent.ACTION_SEND).putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(a, b))))
        val clip = ClipData.newRawUri("", a).apply { addItem(ClipData.Item(b)); addItem(ClipData.Item(a)) }
        assertEquals("only in the clip, one twice", listOf(a, b), files(Intent(Intent.ACTION_SEND_MULTIPLE).apply { clipData = clip }))
        assertEquals(listOf(a), files(Intent(Intent.ACTION_VIEW, a)))
        assertEquals(listOf(a), files(Intent(Intent.ACTION_EDIT, a)))
        assertEquals(emptyList<Uri>(), files(Intent(Intent.ACTION_MAIN)))
    }

    @Test
    fun pathsIntoPrintJetsOwnFoldersAreRefused() {
        val own = Uri.parse("file:///data/data/${app.packageName}/no_backup/library/index.json")
        assertEquals(emptyList<Uri>(), Incoming.filesOf(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, own)))
        assertEquals(emptyList<Uri>(), Incoming.filesOf(Intent(Intent.ACTION_VIEW, own)))
        assertNull(Incoming.of(Intent(Intent.ACTION_VIEW, own)))
        // Something else where the files should be doesn't break it.
        assertNull(Incoming.of(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, "nonsense")))
    }

    @Test
    fun textCanBeKeptToo() {
        assertEquals(listOf("hello"), Incoming.of(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "hello"))?.texts)
        assertEquals(listOf("one", "two"), Incoming.of(Intent(Intent.ACTION_SEND_MULTIPLE).setType("text/plain").putStringArrayListExtra(Intent.EXTRA_TEXT, arrayListOf("one", "two")))?.texts)
        assertNull(Incoming.of(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "  ")))
    }

    /** As Chrome shares a page on Android 14 and later: the link as text, and the site's icon for the share menu in the clip data. */
    private fun page(entry: Entry) = Intent(Intent.ACTION_SEND).setType("text/plain").setComponent(ComponentName(app.packageName, entry.className))
        .putExtra(Intent.EXTRA_SUBJECT, "Example").putExtra(Intent.EXTRA_TEXT, "https://example.org/news").apply { clipData = ClipData.newRawUri("", Uri.parse("content://org.example/icon.png")) }

    @Test
    fun aSharedLinkIsNotItsPreviewPicture() {
        val model = AppModel(app)
        assertTrue(model.openIntent(page(Entry.PRINT)))
        assertEquals("https://example.org/news", model.webLink.value)
        assertNull("the icon isn't printed", model.document.value)

        val kept = Incoming.of(page(Entry.SAVE))!!
        assertEquals(emptyList<Uri>(), kept.files)
        assertEquals(listOf("https://example.org/news"), kept.texts)
    }

    @Test
    fun aSharedFileCountsMoreThanTheTextAndTheClip() {
        val intent = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, a).putExtra(Intent.EXTRA_TEXT, "Look at this")
            .apply { clipData = ClipData.newRawUri("", b) }
        assertEquals(listOf(a), Incoming.filesOf(intent))
        assertEquals("a caption is no file", emptyList<String>(), Incoming.of(intent)!!.texts)
        assertEquals("opened, with others of its folder beside it", listOf(a), Incoming.filesOf(Intent(Intent.ACTION_VIEW, a).apply { clipData = ClipData.newRawUri("", b) }))
    }

    @Test
    fun aTextBesideFilesIsKeptWithThem() {
        val clip = ClipData.newRawUri("", a).apply { addItem(ClipData.Item("Shopping list")) }
        val sent = Incoming.of(Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").apply { clipData = clip })!!
        assertEquals(listOf(a), sent.files)
        assertEquals(listOf("Shopping list"), sent.texts)
    }

    @Test
    fun printJetDoesNotOfferItselfWhenItShares() {
        val file = java.io.File(app.cacheDir, "shared/Letter.txt").apply { parentFile!!.mkdirs(); writeText("x") }
        ScanFiles.share(Robolectric.buildActivity(android.app.Activity::class.java).get(), listOf(file), "text/plain", paper = false)
        val left = shadowOf(app).nextStartedActivity.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)!!.map { it.className }.toSet()
        assertEquals(Entry.entries.map { it.className }.toSet(), left)
    }

    @Test
    fun namesAreSafeAndHaveAnEnding() {
        assertEquals("passwd", Arrivals.fileName("../../etc/passwd", null))
        assertEquals("a.pdf", Arrivals.fileName("C:\\docs\\a.PDF", null))
        assertEquals("Invoice 3.2024.pdf", Arrivals.fileName("Invoice 3.2024", "application/pdf"))
        assertEquals("Document.jpg", Arrivals.fileName(null, "image/jpeg"))
        assertEquals("Book.epub", Arrivals.fileName("Book.epub", null))
        assertEquals("Milk and b", Arrivals.textName("  Milk and bread"))
        assertEquals("an emoji at the tenth place stays whole", "Thank you\uD83D\uDE00", Arrivals.textName("Thank you\uD83D\uDE00 so much"))
    }
}
