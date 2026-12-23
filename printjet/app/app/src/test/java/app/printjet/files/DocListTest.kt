package app.printjet.files

import app.printjet.text.Box
import app.printjet.text.DocText
import app.printjet.text.TextPage
import app.printjet.text.TextPiece
import app.printjet.text.TextSource
import app.printjet.ui.Drop
import app.printjet.ui.arranged
import app.printjet.ui.gridColumns
import app.printjet.ui.run
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The orders, filters and searches of My files, and what the store does for the list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DocListTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val library by lazy { Library(File(tmp.root, "library")) }
    private fun file(name: String, text: String = name) = File(tmp.root, name).apply { writeText(text) }

    private fun doc(name: String, extension: String = "pdf", size: Long = 0, pages: Int = 1, created: Long = 0, changed: Long = created, folder: Boolean = false, place: Int = 0) =
        Doc(name, name, if (folder) "" else extension, size, pages, created, changed, isFolder = folder, place = place)

    @Test
    fun theSheetHasEightOrdersAndCustomIsLast() = assertEquals(
        listOf("Recent", "Name, A to Z", "Name, Z to A", "Created, newest first", "Created, oldest first", "Size, largest first", "Size, smallest first", "Custom"),
        DocSort.entries.map { it.title }
    )

    @Test
    fun eachOrderSortsAsItSays() {
        val docs = listOf(
            doc("b", size = 10, created = 3, changed = 3, place = 2), doc("Äpfel", size = 30, created = 1, changed = 9, place = 0),
            doc("C", size = 10, created = 2, changed = 4, place = 3), doc("Z folder", folder = true, created = 9, place = 1), doc("a folder", folder = true, created = 0, place = 4)
        )
        fun names(sort: DocSort) = sort.of(docs).map { it.name }
        assertEquals(listOf("a folder", "Äpfel", "b", "C", "Z folder"), names(DocSort.NAME_UP))
        assertEquals(names(DocSort.NAME_UP).reversed(), names(DocSort.NAME_DOWN))
        assertEquals(listOf("Z folder", "b", "C", "Äpfel", "a folder"), names(DocSort.CREATED_NEW))
        assertEquals(names(DocSort.CREATED_NEW).reversed(), names(DocSort.CREATED_OLD))
        assertEquals("files, then folders; the same size by name", listOf("Äpfel", "b", "C", "a folder", "Z folder"), names(DocSort.SIZE_LARGE))
        assertEquals("folders are last here too", listOf("b", "C", "Äpfel", "a folder", "Z folder"), names(DocSort.SIZE_SMALL))
        assertEquals(listOf("Äpfel", "Z folder", "b", "C", "a folder"), names(DocSort.CUSTOM))
        assertEquals("Äpfel", names(DocSort.RECENT).first())
        assertEquals("used after all others changed", "b", DocSort.RECENT.of(docs.map { if (it.name == "b") it.copy(used = 10) else it }).first().name)

        val held = mapOf("a folder" to 1, "Z folder" to 3)
        fun sized(sort: DocSort) = sort.of(docs) { held.getValue(it.name) }.map { it.name }
        assertEquals("a folder is as large as what it holds", listOf("Äpfel", "b", "C", "Z folder", "a folder"), sized(DocSort.SIZE_LARGE))
        assertEquals(listOf("b", "C", "Äpfel", "a folder", "Z folder"), sized(DocSort.SIZE_SMALL))
    }

    @Test
    fun theFiltersInTheirOrder() {
        assertEquals(listOf("Starred", "Signed", "Shared", "Large", "Other formats", "PDF", "DOC", "XLS", "PPT", "TXT"), DocFilter.entries.map { it.title })
        fun fits(d: Doc) = DocFilter.entries.filter { it.fits(d) }
        val scan = doc("scan").copy(scanned = true)
        assertEquals("a scan isn't an imported PDF", emptyList<DocFilter>(), fits(scan.copy(pages = 19)))
        assertEquals("from 20 pages on", listOf(DocFilter.LARGE), fits(scan.copy(pages = 20)))
        assertEquals("only scans are large", listOf(DocFilter.PDF), fits(doc("book", pages = 300)))
        assertEquals(listOf(DocFilter.STARRED, DocFilter.SIGNED, DocFilter.SHARED), fits(scan.copy(starred = true, signed = true, shared = true)))
        for ((extension, filter) in mapOf(
            "doc" to DocFilter.DOC, "docx" to DocFilter.DOC, "xls" to DocFilter.XLS, "xlsx" to DocFilter.XLS, "csv" to DocFilter.XLS, "ppt" to DocFilter.PPT, "pptx" to DocFilter.PPT,
            "txt" to DocFilter.TXT, "zip" to DocFilter.OTHER, "jpg" to DocFilter.OTHER, "rtf" to DocFilter.OTHER, "" to DocFilter.OTHER
        )) assertEquals(extension, listOf(filter), fits(doc("a", extension)))
        assertEquals("never a folder", emptyList<DocFilter>(), fits(doc("f", folder = true).copy(starred = true)))
    }

    @Test
    fun chipsAreChosenAndGoToTheFront() {
        var chosen = emptyList<DocFilter>()
        assertTrue("All", chosen.fit(doc("a", "zip")))
        chosen = chosen.toggled(DocFilter.TXT).toggled(DocFilter.PDF)
        assertEquals(listOf(DocFilter.TXT, DocFilter.PDF, DocFilter.STARRED, DocFilter.SIGNED), chosen.chips().take(4))
        assertEquals(DocFilter.entries.toSet(), chosen.chips().toSet())
        assertEquals("any of them", listOf(true, true, false), listOf(doc("a", "txt"), doc("b", "pdf"), doc("c", "zip")).map(chosen::fit))
        assertEquals("the last one off: All again", emptyList<DocFilter>(), chosen.toggled(DocFilter.TXT).toggled(DocFilter.PDF))
    }

    @Test
    fun listsOfEverythingStopAtLockedFoldersAndTheSafe() = runBlocking {
        val open = library.addFolder("Open")
        val inner = library.addFolder("Inner", open.id)
        val locked = library.addFolder("Private", inner.id) { it.copy(lock = ItemLock("x", false)) }
        library.add(file("top.txt")); library.add(file("deep.txt"), folder = inner.id); library.add(file("secret.txt"), folder = locked.id)
        library.add(file("safe.txt"), folder = Library.SAFE)
        library.add(file("own pin.txt")) { it.copy(lock = ItemLock("x", false)) }
        val tree = library.tree
        assertEquals(setOf("Open", "Inner", "Private", "top", "deep", "own pin"), tree.open(null).map { it.name }.toSet())
        assertEquals("once it is open its own contents are listed", listOf("secret"), tree.open(locked.id).map { it.name })
        assertEquals("documents only, the newest first", listOf("own pin", "deep", "top").toSet(), tree.recent().map { it.name }.toSet())
        assertEquals(tree.recent().map { it.changed }.sortedDescending(), tree.recent().map { it.changed })
        assertEquals("anywhere in the name, in any case", listOf("own pin"), tree.open(null).named("N P").map { it.name })
    }

    @Test
    fun theSafeHasABinOfItsOwn() = runBlocking {
        val folder = library.addFolder("Tax", Library.SAFE)
        val secret = library.add(file("secret.txt"), folder = folder.id)
        val open = library.add(file("open.txt"))
        library.bin(listOf(secret.id, open.id))
        assertEquals("the bin of My files says nothing of it", listOf(open.id), library.tree.bin.map { it.id })
        assertEquals(library.tree.bin, library.tree.binOf(null))
        assertEquals(listOf(secret.id), library.tree.binOf(Library.SAFE).map { it.id })
        library.delete(listOf(folder.id).also { library.bin(it) })
        val other = library.add(file("other.txt"), folder = library.addFolder("New", Library.SAFE).id)
        library.bin(listOf(other.id)); library.bin(listOf(other.folder!!))
        library.restore(listOf(other.id))
        assertEquals("its folder is in the bin: the top of the Safe, never My files", Library.SAFE, library.tree[other.id]!!.folder)
    }

    @Test
    fun somethingOutOfABinnedFolderCanBeRestored() = runBlocking {
        val folder = library.addFolder("Old")
        val a = library.add(file("a.txt"), folder = folder.id)
        val b = library.add(file("b.txt"), folder = folder.id)
        library.bin(listOf(folder.id))
        library.restore(listOf(a.id))
        assertNull("the folder is still in the bin", library.tree[a.id]!!.folder)
        assertFalse(library.tree.isBinned(library.tree[a.id]!!))
        assertTrue(library.tree.isBinned(library.tree[b.id]!!))
    }

    @Test
    fun aDocumentOnADocumentMakesAFolderInItsPlace() = runBlocking {
        val docs = listOf("a.txt", "b.txt", "c.txt").map { library.add(file(it)) }
        val folder = library.gather(listOf(docs[0].id), docs[1].id, "Dec 22, Folder 1")!!
        assertEquals(listOf("Dec 22, Folder 1", "c"), library.tree.children(null).map { it.name })
        assertEquals(listOf("b", "a"), library.tree.children(folder.id).map { it.name })
        assertEquals("a.txt", library.fileOf(library.tree[docs[0].id]!!).readText())
        assertNull(library.gather(listOf(docs[0].id), "gone", "x"))
        assertEquals("there after a restart", library.docs.value, Library(library.dir).docs.value)
        // Two of the same name.
        val twin = library.add(file("c.txt", "twin"))
        val both = library.gather(listOf(twin.id), docs[2].id, "Twins")!!
        assertEquals(listOf("c", "c (1)"), library.tree.children(both.id).map { it.name })
        assertEquals("twin", library.fileOf(library.tree.children(both.id)[1]).readText())
    }

    @Test
    fun whatWasMadeFromAnOldFileIsntKeptBesideTheNewOne() = runBlocking {
        val doc = library.add(file("a.txt"))
        library.beside(doc) { File(it, "x").writeText("1") }
        assertTrue(File(library.side(doc), "x").isFile)
        library.replace(doc.id, file("b.txt")) { it.copy(changed = doc.changed + 1) }
        library.beside(doc) { File(it, "x").writeText("old") }
        assertFalse(File(library.side(doc), "x").exists())
        library.delete(listOf(doc.id))
        library.beside(doc) { File(it, "x").writeText("old") }
        assertFalse(library.side(doc).exists())
    }

    @Test
    fun contentIsFoundInAnyCaseAcrossLinesAndOnlyWhereItWasRead() = runBlocking {
        val search = ContentSearch(library)
        val doc = library.add(file("a.txt"))
        assertTrue(search.isUnread(doc))
        assertNull(search.find(doc, "rent"))
        DocText.keep(library, doc, listOf("First page", "one two three four five six seven eight nine ten the monthly RENT\n  for March is due, " + "word ".repeat(60)))
        assertFalse(search.isUnread(doc))
        val hit = search.find(doc, "rent for march")!!
        assertEquals(1, hit.page)
        assertEquals("RENT for March", hit.excerpt.substring(hit.start, hit.end))
        assertTrue(hit.excerpt, hit.excerpt.startsWith("…") && hit.excerpt.endsWith("word…") && hit.excerpt.length < 200)
        assertEquals("the end of the text", "page", search.find(doc, "page")!!.run { excerpt.substring(start, end) })
        assertNull(search.find(doc, "april"))
        assertFalse("nothing to read in an archive", search.isUnread(library.add(file("b.zip"))))
        assertFalse("nor in what PrintJet only keeps", search.isUnread(library.add(file("c.odt"))))
        assertEquals("a b", searched(" a\n\tb "))
    }

    @Test
    fun everyPlaceIsMarkedOnItsLine() = runBlocking {
        val doc = library.add(file("a.txt"))
        fun line(id: Int, top: Float, text: String) = TextPiece(id, Box(0.1f, top, 0.9f, top + 0.1f), text)
        DocText.keepLayout(library, doc, listOf(
            TextPage(listOf(line(0, 0f, "0123456789"), line(1, 0.2f, "ab ab 6789")), TextSource.SEEN),
            TextPage(listOf(line(0, 0f, "the rent is"), line(1, 0.2f, "due"), line(2, 0.4f, "שלום ab")), TextSource.SEEN)
        ))
        val search = ContentSearch(library)
        fun marks(text: String) = search.places(doc, text).map { p -> p.hit.page to p.marks.map { b -> listOf(b.left, b.right, b.top).map { (it * 100).roundToInt() } } }
        assertEquals("the share of the line that its letters have", listOf(0 to listOf(listOf(26, 50, 0))), marks("234"))
        assertEquals(listOf(0 to listOf(listOf(10, 26, 20)), 0 to listOf(listOf(34, 50, 20)), 1 to listOf(listOf(10, 33, 40))), marks("AB"))
        assertEquals("over two lines", listOf(1 to listOf(listOf(75, 90, 0), listOf(10, 90, 20))), marks("is due"))
        DocText.keep(library, doc, listOf("ab"))
        assertEquals("nobody knows where", emptyList<Box>(), ContentSearch(library).places(doc, "ab").single().marks)
    }

    @Test
    fun aLongWordAroundWhatIsFoundIsCutNotLost() {
        val doc = runBlocking { library.add(file("a.txt")) }
        DocText.keep(library, doc, listOf("x".repeat(500) + "needle" + "y".repeat(500)))
        val hit = ContentSearch(library).find(doc, "needle")!!
        assertEquals("needle", hit.excerpt.substring(hit.start, hit.end))
        assertTrue(hit.excerpt.length < 200)
    }

    @Test
    fun theGridHasAColumnForEvery105Dp() =
        assertEquals(listOf(3, 3, 3, 3, 7, 3), listOf(320, 360, 411, 419, 800, 280).map { gridColumns(it) })

    @Test
    fun largeTextHasWiderTiles() =
        assertEquals(listOf(2, 2, 2, 2, 5, 1), listOf(320, 360, 411, 419, 800, 280).map { gridColumns(it, large = true) })

    @Test
    fun aDraggedItemGoesBesideAnother() {
        val docs = listOf("a", "b", "c", "d").map { doc(it) }
        assertEquals(listOf("b", "c", "a", "d"), arranged(docs, docs[0], Drop.Beside("c", after = true)))
        assertEquals(listOf("a", "d", "b", "c"), arranged(docs, docs[3], Drop.Beside("b", after = false)))
        assertEquals(listOf("a", "b", "c", "d"), arranged(docs, docs[1], Drop.Beside("a", after = true)))
    }

    @Test
    fun aFingerMarksARunAndTakesItBack() {
        val ids = listOf("a", "b", "c", "d", "e")
        assertEquals(setOf("b", "c", "d"), run(ids, emptySet(), "b", "d", on = true))
        assertEquals("back again", setOf("e", "b"), run(ids, setOf("e"), "b", "b", on = true))
        assertEquals("the first was marked: unmark", setOf("a", "e"), run(ids, ids.toSet(), "d", "b", on = false))
        assertNotNull(run(ids, setOf("a"), "b", "bin", on = true))
    }

    @Test
    fun twoThousandDocumentsAreSortedAndSearchedQuickly() {
        val docs = (0 until 2000).map { doc("Letter ${it * 7919 % 2000}", place = it).copy(folder = if (it % 3 == 0) "f${it % 20}" else null) } + (0 until 20).map { doc("f$it", folder = true, place = 3000 + it) }
        DocSort.NAME_UP.of(docs)
        val start = System.nanoTime()
        val tree = DocTree(docs)
        val list = DocSort.NAME_UP.of(tree.open(null)).named("letter 1")
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue(list.size > 500)
        assertTrue("$ms ms", ms < 500)
    }
}
