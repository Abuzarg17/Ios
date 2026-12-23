package app.printjet.files

import android.net.Uri
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** My files on disk: what is kept, under which name, and what is there after a restart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val dir by lazy { File(tmp.root, "library") }
    private fun file(name: String, text: String = name) = File(tmp.root, name).apply { writeText(text) }

    @Test
    fun aFileIsKeptUnderItsNameAndIsThereAfterARestart() = runBlocking {
        val library = Library(dir)
        val note = library.add(file("Letter.TXT", "hello"))
        assertEquals("Letter", note.name)
        assertEquals("txt", note.extension)
        assertEquals(Kind.TEXT, note.kind)
        assertEquals("Letter.txt", library.fileOf(note).name)
        assertEquals("hello", library.fileOf(note).readText())
        assertTrue("the original stays", File(tmp.root, "Letter.TXT").exists())
        assertEquals(listOf(note), Library(dir).docs.value)
    }

    @Test
    fun aTakenNameGetsANumberPerFolderAndType() = runBlocking {
        val library = Library(dir)
        val a = file("a.txt")
        assertEquals("a", library.add(a).name)
        assertEquals("a (1)", library.add(a).name)
        assertEquals("A (2)", library.add(a, "A").name)
        assertEquals("another folder", "a", library.add(a, folder = "f").name)
        assertEquals("another type", "a", library.add(file("a.csv")).name)
        // Moving and renaming keep to it too.
        val moved = library.update(library.docs.value.first { it.folder == "f" }.id) { it.copy(folder = null) }
        assertEquals("a (3)", moved?.name)
        assertEquals("a.txt", library.fileOf(moved!!).readText())
    }

    @Test
    fun renamingMovesTheFileAndUnsafeNamesAreCleaned() = runBlocking {
        val library = Library(dir)
        val doc = library.add(file("a.txt"), "Rent/March: \"2026\"")
        assertEquals("Rent March   2026", doc.name)
        val renamed = library.update(doc.id) { it.copy(name = "../..", starred = true) }!!
        assertEquals("a name can't lead out of the folder", "Document", renamed.name)
        assertTrue(renamed.starred)
        assertTrue(library.fileOf(renamed).isFile)
        assertFalse(library.fileOf(doc).exists())
        assertNull(library.update("gone") { it })
        assertEquals("long names fit Android's 255 bytes", 200, Library.clean("ü".repeat(300)).toByteArray().size)
    }

    @Test
    fun foldersMoveCopyAndGoWithAllTheyHold() = runBlocking {
        val library = Library(dir)
        val bills = library.addFolder("Bills")
        val old = library.addFolder("Old", bills.id)
        val a = library.add(file("a.txt"), folder = bills.id)
        val b = library.add(file("b.txt"), folder = old.id)
        assertEquals("a file and a folder can share a name", "Bills", library.add(file("Bills.txt")).name)
        assertEquals("Bills (1)", library.addFolder("bills").name.replaceFirstChar { it.uppercase() })
        assertEquals(listOf("Bills", "Old"), library.tree.around(b).map { it.name })
        assertEquals(setOf(old.id, a.id, b.id), library.tree.under(bills.id).map { it.id }.toSet())

        library.move(listOf(bills.id), old.id)
        assertNull("a folder can't go into one it holds", library.tree[bills.id]!!.folder)

        val copy = library.copy(listOf(bills.id), bills.id).single()
        assertEquals("copied into itself it holds what it held", 3, library.tree.under(copy.id).size)
        val copied = library.tree.under(copy.id).single { it.name == "b" }
        assertEquals("b.txt", library.fileOf(copied).readText())
        library.delete(listOf(copy.id))
        assertFalse(library.fileOf(copied).exists())
        assertEquals("b.txt", library.fileOf(b).readText())

        library.move(listOf(b.id), null)
        library.arrange(listOf(b.id, bills.id))
        assertEquals(listOf(b.id, bills.id), library.tree.children(null).map { it.id }.take(2))
        assertEquals(library.docs.value, Library(dir).docs.value)
    }

    @Test
    fun theBinHidesAndGivesBack() = runBlocking {
        val library = Library(dir)
        val bills = library.addFolder("Bills")
        val a = library.add(file("a.txt"), folder = bills.id)
        library.bin(listOf(bills.id))
        assertEquals(emptyList<Doc>(), library.tree.children(null))
        assertEquals("one entry, with what it holds", listOf(bills.id), library.tree.bin.map { it.id })
        assertTrue("found by nothing", library.tree.isHidden(library.tree[a.id]!!))
        // Something else takes the name meanwhile.
        library.addFolder("Bills")
        library.restore(listOf(bills.id))
        assertEquals("Bills (1)", library.tree[bills.id]!!.name)
        assertFalse(library.tree.isHidden(library.tree[a.id]!!))

        library.bin(listOf(a.id))
        library.delete(listOf(bills.id))
        assertNull("deleted with its folder", library.tree[a.id])

        val c = library.add(file("c.txt"), folder = library.addFolder("Gone").id)
        library.bin(listOf(c.id))
        library.bin(listOf(c.folder!!))
        library.restore(listOf(c.id))
        assertNull("its folder is in the bin: back at the top", library.tree[c.id]!!.folder)
    }

    @Test
    fun whatIsKeptBesideAFileGoesWithIt() = runBlocking {
        val library = Library(dir)
        val side = tmp.newFolder("side").apply { File(this, "${Library.SCAN}/pages.json").run { parentFile!!.mkdirs(); writeText("[]") } }
        val scan = library.add(file("scan.txt"), side = side)
        assertTrue(scan.scanned)
        val copy = library.copy(listOf(scan.id), null).single()
        assertTrue(File(library.side(copy), "scan/pages.json").isFile)
        val edited = library.replace(scan.id, file("other.txt"), side) { it.copy(signed = true) }!!
        assertTrue(edited.scanned)
        assertTrue(edited.signed)
        assertEquals("other.txt", library.fileOf(edited).readText())
        assertEquals("the name stays", "scan", edited.name)
        val plain = library.replace(scan.id, file("third.txt"))!!
        assertFalse("another tool changed the file: the scan's pages don't fit any more", plain.scanned)
        assertFalse(library.side(plain).exists())
        assertEquals(library.docs.value, Library(dir).docs.value)
    }

    @Test
    fun aKindOfDocumentHasItsFolderUntilTheUserDeletesIt() = runBlocking {
        val library = Library(dir)
        library.addFolder("Receipts")
        val folder = library.folderFor(AutoFolder.RECEIPTS)!!
        assertEquals("the user's own folder stays the user's", "Receipts (1)", library.tree[folder]!!.name)
        library.update(folder) { it.copy(name = "Shopping") }
        val again = Library(dir)
        assertEquals("renamed and after a restart it is still the one", folder, again.folderFor(AutoFolder.RECEIPTS))
        assertEquals(AutoFolder.RECEIPTS, again.autoOf(again.tree[folder]!!))
        val cards = again.folderFor(AutoFolder.ID_CARDS)
        assertEquals("another kind, another folder", "ID cards", again.tree[cards]!!.name)

        again.bin(listOf(folder))
        assertNull("in the bin", again.folderFor(AutoFolder.RECEIPTS))
        again.restore(listOf(folder))
        assertEquals(folder, again.folderFor(AutoFolder.RECEIPTS))
        again.delete(listOf(folder))
        assertNull("deleted: not made again", Library(dir).folderFor(AutoFolder.RECEIPTS))
    }

    @Test
    fun aLockedFolderAndTheSafeStayOutOfLists() = runBlocking {
        val library = Library(dir)
        val private = library.addFolder("Private") { it.copy(lock = ItemLock("x", false)) }
        val inside = library.add(file("a.txt"), folder = private.id)
        val safe = library.add(file("b.txt"), folder = Library.SAFE)
        val open = library.add(file("c.txt"))
        assertTrue(library.tree.isHidden(inside))
        assertFalse("the locked folder itself shows", library.tree.isHidden(private))
        assertTrue(library.tree.isHidden(safe))
        assertTrue(library.tree.isInSafe(safe))
        assertTrue("in a locked folder, the second of two", library.isPrivate(listOf(library.uriOf(open), library.uriOf(inside))))
        assertTrue("in the Safe", library.isPrivate(listOf(library.uriOf(safe))))
        assertFalse(library.isPrivate(listOf(library.uriOf(open), Uri.parse("content://mail/1"))))
        library.update(open.id) { it.copy(lock = ItemLock("x", false)) }
        assertTrue("with a PIN of its own", library.isPrivate(listOf(library.uriOf(open))))
        val within = library.addFolder("Within", private.id)
        val bills = library.addFolder("Bills")
        val places = listOf(Library.SAFE, private.id, within.id, bills.id, null)
        assertEquals("what goes in there is private", listOf(true, true, true, false, false), places.map { library.tree.isShut(it) })
        assertEquals(listOf(safe.id), library.tree.children(Library.SAFE).map { it.id })
        assertEquals(library.docs.value, Library(dir).docs.value)
    }

    @Test
    fun whatIsMadeFromPrivateDocumentsStaysPrivate() = runBlocking {
        val library = Library(dir)
        val pin = ItemLock("x", false)
        val open = library.add(file("open.txt"))
        val locked = library.add(file("locked.txt")) { it.copy(lock = pin) }
        val private = library.addFolder("Private") { it.copy(lock = ItemLock("y", false)) }
        val inside = library.add(file("inside.txt"), folder = private.id)
        val safe = library.add(file("safe.txt"), folder = Library.SAFE)
        val converted = library.folderFor(AutoFolder.CONVERTED)
        suspend fun made(folder: String?, vararg from: Doc) = library.add(file("made.txt"), folder = folder, from = from.toList())

        made(converted, open).let { assertEquals("nothing private", converted to null, it.folder to it.lock) }
        made(converted, open, locked).let { assertEquals("the PIN of the second", converted to pin, it.folder to it.lock) }
        assertEquals("not out of the locked folder", private.id, made(converted, open, inside).folder)
        assertEquals("nor out of the Safe", Library.SAFE, made(null, open, safe).folder)
        assertEquals("in the Safe is private enough", Library.SAFE, made(Library.SAFE, safe, inside).folder)
        val bills = library.addFolder("Bills")
        library.move(listOf(locked.id), bills.id)
        assertEquals("what a folder holds counts", pin, made(null, bills).lock)
        library.update(locked.id) { it.copy(lock = null) }
        assertNull("the PIN was taken away since the tool was opened", made(null, locked).lock)
    }

    @Test
    fun deletingTakesTheFileAndManyAtOnceLoseNothing() = runBlocking {
        val library = Library(dir)
        val all = (1..30).map { n -> async(Dispatchers.IO) { library.add(file("f$n.txt"), "same") } }.awaitAll()
        assertEquals(30, library.docs.value.map { it.name }.toSet().size)
        library.delete(all.take(29).map { it.id }.toSet())
        assertEquals(listOf(all.last().id), library.docs.value.map { it.id })
        assertEquals(setOf(all.last().id, "index.json", "index.second.json"), dir.list()!!.toSet())
        assertEquals(1, Library(dir).docs.value.size)
    }

    @Test
    fun aMissingFileOrADamagedIndexLosesNothingElse() = runBlocking {
        val library = Library(dir)
        val a = library.add(file("a.txt"))
        val b = library.add(file("b.txt", "the text"))
        library.fileOf(a).delete()
        assertEquals(listOf(b), Library(dir).docs.value)
        damage()
        val found = Library(dir)
        val again = found.docs.value.single()
        assertEquals(listOf(b.id, "b", "txt"), listOf(again.id, again.name, again.extension))
        assertEquals("the text", found.fileOf(again).readText())
    }

    private fun damage(vararg lists: String = arrayOf("index.json", "index.second.json")) = lists.forEach { File(dir, it).writeText("{") }

    @Test
    fun aDamagedListIsReadFromTheSecondOne() = runBlocking {
        val library = Library(dir)
        val folder = library.addFolder("Private")
        val doc = library.add(file("a.txt"), folder = folder.id)
        val will = library.add(file("will.txt"), folder = Library.SAFE)
        // The last change is what made it private: an older list would show it.
        library.update(folder.id) { it.copy(lock = ItemLock("pin", false)) }
        for (bad in listOf("{", "", "{\"docs\":[{}]}")) {
            File(dir, "index.json").writeText(bad)
            val again = Library(dir)
            assertEquals(library.docs.value, again.docs.value)
            assertTrue(again.tree.isPrivate(doc) && again.tree.isPrivate(will))
            assertEquals("nothing to tell", 0, again.strays)
        }
        File(dir, "index.json").delete()
        assertEquals("nor if it is gone", library.docs.value, Library(dir).docs.value)
    }

    @Test
    fun withBothListsDamagedNothingShowsInTheOpen() = runBlocking {
        val library = Library(dir)
        library.add(file("a.txt")) { it.copy(lock = ItemLock("pin", false)) }
        library.add(file("will.txt"), folder = Library.SAFE)
        library.add(file("b.txt"))
        damage()
        val again = Library(dir)
        assertEquals("every file is there", setOf("a", "will", "b"), again.docs.value.map { it.name }.toSet())
        assertTrue("in the Safe", again.docs.value.all(again.tree::isInSafe))
        assertEquals("and it is told", 3, again.strays)
        assertEquals("{", File(dir, "index.damaged.json").readText())
        val later = Library(dir)
        assertEquals("the same after the next start", again.docs.value.toSet(), later.docs.value.toSet())
        assertEquals("the first start may have been a reminder's, without a screen", 3, later.strays)
        later.toldOfStrays()
        assertEquals("told once", listOf(0, 0), listOf(later.strays, Library(dir).strays))
    }

    /** As PrintJet 0.11.3 wrote it, with one list only. */
    private val before = """{"docs":[
        {"id":"r","name":"Room","extension":"","size":0,"pages":0,"created":1,"changed":1,"isFolder":true,"icon":"home","place":0,"starred":false,"signed":false,"shared":false,"scanned":false,"lock":{"pin":"kept-room","fingerprint":true},"used":5},
        {"id":"a","name":"Letter","extension":"txt","size":4,"pages":0,"created":2,"changed":3,"folder":"r","isFolder":false,"place":0,"starred":true,"signed":true,"shared":false,"scanned":false,"reminder":{"at":99,"text":"Pay","again":120},"used":0},
        {"id":"b","name":"Will","extension":"txt","size":4,"pages":0,"created":2,"changed":2,"folder":"safe","isFolder":false,"place":0,"starred":false,"signed":false,"shared":false,"scanned":false,"used":0},
        {"id":"c","name":"Shown","extension":"txt","size":4,"pages":0,"created":2,"changed":2,"folder":"safe-2","isFolder":false,"place":0,"starred":false,"signed":false,"shared":false,"scanned":false,"used":0},
        {"id":"d","name":"Old","extension":"txt","size":4,"pages":0,"created":2,"changed":2,"isFolder":false,"place":3,"starred":false,"signed":false,"shared":true,"scanned":false,"binned":77,"lock":{"pin":"kept-old","fingerprint":false},"used":0}
        ],"autos":{"SCANS":"r"}}"""

    @Test
    fun allOfAnOlderPrintJetStaysAndHasASecondListFromTheFirstStartOn() {
        for ((id, name) in listOf("a" to "Letter", "b" to "Will", "c" to "Shown", "d" to "Old")) File(File(dir, id).apply { mkdirs() }, "$name.txt").writeText("text")
        File(dir, "index.json").writeText(before)
        fun check(what: String, l: Library) = l.docs.value.associateBy { it.id }.let { d ->
            assertEquals(what, setOf("r", "a", "b", "c", "d"), d.keys)
            assertEquals(what, listOf("r", Library.SAFE, Library.DECOY, null), listOf("a", "b", "c", "d").map { d[it]!!.folder })
            assertEquals(what, listOf(ItemLock("kept-room", true), ItemLock("kept-old", false)), listOf(d["r"]!!.lock, d["d"]!!.lock))
            assertEquals(what, Reminder(99, "Pay", 120), d["a"]!!.reminder)
            assertTrue(what, d["a"]!!.starred && d["a"]!!.signed && d["d"]!!.shared && d["d"]!!.binned == 77L && d["r"]!!.icon == "home")
            assertEquals(what, listOf("text", "text"), listOf("a", "d").map { l.fileOf(d[it]!!).readText() })
            assertEquals(what, 0, l.strays)
        }
        check("the first start", Library(dir))
        File(dir, "index.json").writeText("{")
        check("damaged before anything was changed", Library(dir))
        File(dir, "index.second.json").writeText("{")
        check("and the other one was mended", Library(dir))
    }

    @Test
    fun closedBetweenTheTwoListsTheOlderOneIsNotKept() = runBlocking {
        val library = Library(dir)
        val doc = library.add(file("a.txt"))
        val second = File(dir, "index.second.json")
        val old = second.readText()
        library.update(doc.id) { it.copy(lock = ItemLock("pin", false)) }
        second.writeText(old)
        assertTrue(Library(dir).docs.value.single().lock != null)
        File(dir, "index.json").writeText("{")
        assertEquals("the PIN is still there", ItemLock("pin", false), Library(dir).docs.value.single().lock)
    }

    @Test
    fun aDocumentThatNoListKnowsShowsOnlyWhereNothingIsPrivate() = runBlocking {
        val library = Library(dir)
        val b = library.add(file("b.txt"))
        fun stray(name: String) = File(File(dir, name).apply { mkdirs() }, "$name.txt").writeText("text")
        stray("one")
        assertEquals("an older PrintJet was closed before it wrote the list", null, Library(dir).tree["one"]!!.folder)
        library.update(b.id) { it.copy(lock = ItemLock("pin", false)) }
        stray("two")
        val again = Library(dir)
        assertEquals(Library.SAFE, again.tree["two"]!!.folder)
        assertEquals(null, again.tree[b.id]!!.folder)
    }

    @Test
    fun closedWhileACopyOfAPrivateDocumentIsKeptItIsNeitherLostNorInTheOpen() = runBlocking {
        val library = Library(dir)
        val locked = library.add(file("a.txt")) { it.copy(lock = ItemLock("pin", false)) }
        val inSafe = library.add(file("b.txt"), folder = Library.SAFE)
        for (doc in listOf(locked, inSafe)) for (copies in listOf(true, false)) {
            val new = if (copies) library.copy(listOf(doc.id), doc.folder).single() else library.add(file("new.txt"), from = listOf(doc))
            // As it was before the last step.
            assertTrue(File(dir, new.id).renameTo(File(dir, "${new.id}.part")))
            val again = Library(dir)
            assertTrue("private", again.tree.isPrivate(again.tree[new.id]!!))
            assertEquals(if (copies) library.fileOf(doc).readText() else "new.txt", again.fileOf(again.tree[new.id]!!).readText())
            assertFalse("nothing half-made", folders().any { it.endsWith(".part") })
        }
    }

    @Test
    fun theListIsWrittenBeforeANewDocumentGetsItsFolder() = runBlocking {
        val library = Library(dir)
        val locked = library.add(file("a.txt")) { it.copy(lock = ItemLock("pin", false)) }
        File(dir, "index.json.part").mkdirs()
        val seen = mutableSetOf<String>()
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val watch = launch(Dispatchers.IO) { while (!done.get()) seen += folders() }
        repeat(20) { assertTrue(runCatching { library.copy(listOf(locked.id), null) }.isFailure) }
        done.set(true)
        watch.join()
        assertEquals("never one that no list knows", setOf(locked.id), seen.filterNot { it.endsWith(".part") }.toSet())
    }

    @Test
    fun closedWhileALockedDocumentGetsAnotherNameItKeepsItsPin() = runBlocking {
        val library = Library(dir)
        val doc = library.add(file("a.txt")) { it.copy(lock = ItemLock("pin", false), starred = true) }
        assertTrue(library.fileOf(doc).renameTo(File(library.fileOf(doc).parentFile, "Will.txt")))
        assertEquals(listOf(doc.copy(name = "Will")), Library(dir).docs.value)
    }

    @Test
    fun aCancelledCopyLeavesNothing() = runBlocking {
        val library = Library(dir)
        val folder = library.addFolder("Bills")
        val big = File(tmp.root, "big.txt").apply { writeBytes(ByteArray(2_000_000)) }
        repeat(100) { library.add(big, folder = folder.id) }
        val before = library.docs.value
        val folders = dir.list()!!.toSet()
        val job = launch(Dispatchers.Default) { library.copy(listOf(folder.id), null) }
        while (dir.list()!!.size < folders.size + 2) Thread.sleep(1)
        job.cancelAndJoin()
        assertEquals(before, library.docs.value)
        assertEquals(folders, dir.list()!!.toSet())
    }

    private fun folders() = dir.listFiles { f -> f.isDirectory }.orEmpty().map { it.name }.toSet()

    @Test
    fun severalComeTogetherOrNotAtAll() = runBlocking {
        val library = Library(dir)
        val side = File(tmp.root, "side").apply { mkdirs(); File(this, "text.json").writeText("{}") }
        val given = file("given.txt")
        val made = library.addAll(listOf(NewDoc(file("a.txt"), side = side), NewDoc(file("b.txt"), "a"), NewDoc(given, take = true)))
        assertEquals(listOf("a", "a (1)", "given"), made.map { it.name })
        assertEquals(made, library.docs.value)
        assertEquals("{}", File(library.side(made[0]), "text.json").readText())
        assertTrue("copied", File(tmp.root, "a.txt").exists())
        assertFalse("moved", given.exists())
        assertEquals("given.txt", library.fileOf(made[2]).readText())

        val c = file("c.txt")
        assertTrue(runCatching { library.addAll(listOf(NewDoc(c, take = true), NewDoc(File(tmp.root, "gone.txt")))) }.isFailure)
        assertEquals("the first one went again", made, library.docs.value)
        assertEquals("back where it was", "c.txt", c.readText())
        assertEquals(made.map { it.id }.toSet(), folders())
    }

    /** A full phone: the copies still found room, the list doesn't. */
    @Test
    fun aListThatCannotBeWrittenLeavesEverythingAsItWas() = runBlocking {
        val library = Library(dir)
        val pin = ItemLock("1", false)
        val bills = library.addFolder("Bills")
        val a = library.add(file("a.txt")) { it.copy(lock = pin) }
        val before = library.docs.value
        val folders = folders()
        val list = File(dir, "index.json.part").apply { mkdirs() }
        val taken = file("taken.txt")
        suspend fun fails(what: String, change: suspend () -> Unit) {
            val e = runCatching { change() }.exceptionOrNull()
            assertEquals(what, "The list of files couldn't be saved. The phone may be full.", e?.message)
            assertEquals(what, before, library.docs.value)
            assertEquals(what, folders, folders() - list.name)
            assertEquals(what, "a.txt", library.fileOf(a).readText())
        }
        fails("add") { library.addAll(listOf(NewDoc(file("b.txt")), NewDoc(taken, take = true)), from = listOf(a)) }
        assertEquals("back where it was", "taken.txt", taken.readText())
        fails("copy") { library.copy(listOf(a.id), bills.id) }
        fails("rename") { library.update(a.id) { it.copy(name = "b") } }
        fails("folder") { library.folderFor(AutoFolder.SCANS) }
        list.deleteRecursively()
        assertEquals("and so it is after a restart, with its PIN", before, Library(dir).docs.value)
        val scans = library.folderFor(AutoFolder.SCANS)
        assertEquals(AutoFolder.SCANS.title, library.tree[scans]?.name)
    }

    /** Closed while it copies: half of it would come without the PIN of what it was made from. */
    @Test
    fun whatWasNotFinishedIsGoneAfterARestart() = runBlocking {
        val library = Library(dir)
        val a = library.add(file("a.txt"))
        File(dir, "${a.id.reversed()}.part").apply { mkdirs(); File(this, "b.txt").writeText("half") }
        assertEquals(listOf(a), Library(dir).docs.value)
        assertEquals(setOf(a.id), folders())
    }

    @Test
    fun aCancelledAddLeavesNothing() = runBlocking {
        val library = Library(dir)
        lateinit var job: Job
        job = launch(Dispatchers.Default, CoroutineStart.LAZY) { library.addAll(List(20) { NewDoc(file("$it.txt")) }) { it.also { job.cancel() } } }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(emptyList<Doc>(), library.docs.value)
        assertEquals(emptySet<String>(), folders())
    }

    @Test
    fun aChangeIsMadeEvenIfItsScreenGoesAwayMeanwhile() = runBlocking {
        val library = Library(dir)
        val doc = library.add(file("a.txt"))
        val busy = CountDownLatch(1)
        val done = CountDownLatch(1)
        val first = launch(Dispatchers.IO) { library.update(doc.id) { busy.countDown(); done.await(); it.copy(starred = true) } }
        busy.await()
        val second = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { library.update(doc.id) { it.copy(name = "b") } }
        second.cancel()
        done.countDown()
        joinAll(first, second)
        assertEquals("b", library.tree[doc.id]!!.name)
    }

    @Test
    fun aPartOfAPrivateDocumentIsAsPrivateAsThat() = runBlocking {
        val library = Library(dir)
        val open = library.add(file("open.txt"))
        val locked = library.add(file("locked.txt")) { it.copy(lock = ItemLock("1234", fingerprint = false)) }
        val part = file("pages.txt")
        val uri = Uri.fromFile(part)
        assertFalse("nothing is known of it", library.isPrivate(listOf(uri)))
        library.madeFrom(part, listOf(open, locked))
        assertTrue(library.isPrivate(listOf(uri)))
        assertEquals(listOf(open, locked), library.sourcesOf(listOf(uri, library.uriOf(open))))
        assertEquals("1234", library.add(part, from = library.sourcesOf(listOf(uri))).lock?.pin)
        library.madeFrom(part, listOf(open))
        assertFalse(library.isPrivate(listOf(uri)))
        library.madeFrom(part, listOf(open), secret = true)
        assertTrue("a password was typed for it", library.isPrivate(listOf(uri)))
        assertEquals("which is no PIN", null, library.add(part, from = library.sourcesOf(listOf(uri))).lock)
        library.madeFrom(part, listOf(locked))
        library.delete(listOf(locked.id))
        assertTrue("also when that is gone", library.isPrivate(listOf(uri)))
        assertEquals("1234", library.add(part, from = library.sourcesOf(listOf(uri))).lock?.pin)
        library.madeFrom(part, emptyList())
        assertFalse("another file by the same name", library.isPrivate(listOf(uri)))
    }

    @Test
    fun aDocumentIsFoundByItsFile() = runBlocking {
        val library = Library(dir)
        val doc = library.add(file("a.txt"))
        val before = library.uriOf(doc)
        assertEquals(doc, library.docAt(before))
        assertNull("nothing beside it", library.docAt(Uri.fromFile(File(library.side(doc), "a.txt"))))
        assertNull(library.docAt(Uri.fromFile(file("a.txt"))))
        assertNull(library.docAt(Uri.parse("content://a/b")))
        // It gets another name while a tool has it open: from the AI, or in a second window.
        val old = library.fileOf(doc)
        val renamed = library.update(doc.id) { it.copy(name = "b") }!!
        assertFalse(old.exists())
        assertEquals(renamed, library.docAt(before))
        assertEquals(renamed, library.docAt(library.uriOf(renamed)))
        assertEquals(library.fileOf(renamed), library.fileNow(old))
        assertEquals("not one of ours", file("a.txt"), library.fileNow(file("a.txt")))
        library.delete(listOf(doc.id))
        assertNull(library.docAt(before))
    }

    @Test
    fun aLongNameKeepsWhatTellsItApart() {
        val name = Library.clean("Я".repeat(150), ", page 12")
        assertTrue(name, name.endsWith("Я, page 12"))
        assertTrue(name.toByteArray().size <= 200)
        assertEquals("Report, page 1 2", Library.clean("Report", ", page 1/2"))
    }

    @Test
    fun aNameNeverEndsInHalfAnEmoji() = runBlocking {
        assertEquals("a".repeat(197), Library.clean("a".repeat(197) + "\uD83D\uDE00"))
        assertEquals("\uD83D\uDE00".repeat(50), Library.clean("\uD83D\uDE00".repeat(60)))
        // Someone else's cut, such as the first ten characters of a shared text.
        val library = Library(dir)
        val doc = library.add(file("a.txt"), "Thank you\uD83D") { it.copy(starred = true) }
        assertEquals("Thank you", doc.name)
        assertEquals("the same after a restart", listOf(doc), Library(dir).docs.value)
    }

    @Test
    fun oneBigFileCanBeCancelledToo() = runBlocking {
        val library = Library(dir)
        val big = File(tmp.root, "film.mp4").apply { outputStream().use { o -> repeat(300) { o.write(ByteArray(1_000_000)) } } }
        val film = library.add(big) { it.copy(starred = true) }
        val folders = dir.list()!!.toSet()
        val job = launch(Dispatchers.Default) { library.copy(listOf(film.id), null) }
        while (dir.list()!!.none { it.endsWith(".part") && !it.startsWith("index") }) Thread.sleep(1)
        job.cancelAndJoin()
        assertEquals(listOf(film), library.docs.value)
        assertEquals(folders, dir.list()!!.toSet())
        assertFalse("a copy starts without a star", library.copy(listOf(film.id), null).single().starred)
    }
}
