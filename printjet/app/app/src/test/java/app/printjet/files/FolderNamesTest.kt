package app.printjet.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** What a document or folder may be called, and the names offered for folders. */
class FolderNamesTest {

    private fun folder(id: String, name: String, inside: String? = null) = Doc(id, name, "", 0, 0, 0, folder = inside, isFolder = true)
    private fun file(id: String, name: String, inside: String? = null) = Doc(id, name, "pdf", 1, 1, 0, folder = inside)

    @Test
    fun emptyNamesAndForbiddenCharactersAreRefused() {
        val tree = DocTree(emptyList())
        fun problem(name: String) = NameRules.problem(name, "pdf", false, null, tree)
        for (bad in listOf("", "  ") + "\\/?%*|\"<>:".map { "a${it}b" }) assertNotNull(bad, problem(bad))
        assertEquals("A name can't have any of these: \\ / ? % * | \" < > :", problem("50%"))
        assertEquals("A name can't start with a dot.", problem(".hidden"))
        assertEquals("This name is too long.", problem("a".repeat(201)))
        for (good in listOf("Dec 22, Folder 1", "Größe (1)", "  spaces around ", "2026-12-22", "a.b", "نموذج")) assertNull(good, problem(good))
    }

    @Test
    fun aTakenNameIsRefusedPerFolderAndFilesAndFoldersApart() {
        val tree = DocTree(listOf(folder("f", "Bills"), file("a", "Report"), file("b", "Letter"), file("c", "Inside", "f")))
        assertEquals("There is already a file with this name.", NameRules.problem("report", "pdf", false, null, tree, except = "b"))
        assertEquals("There is already a folder with this name.", NameRules.problem("Bills ", "", true, null, tree))
        assertNull("its own name", NameRules.problem("Report", "pdf", false, null, tree, except = "a"))
        assertNull("a folder may be called like a file", NameRules.problem("Report", "", true, null, tree))
        assertNull("another folder", NameRules.problem("Report", "pdf", false, "f", tree))
    }

    @Test
    fun theOfferedNamesAreThereUntilTheyAreUsed() {
        val all = FolderName.offered(DocTree(emptyList()), null)
        assertEquals(listOf("Work", "Personal", "Education"), all.map { it.first })
        assertEquals(
            listOf(
                listOf("Contracts", "Invoices", "Receipts", "Taxes", "Projects"),
                listOf("Cheques", "Health", "Home", "Contracts", "Documents"),
                listOf("Assignments", "Presentations", "Materials", "Timetables")
            ), all.map { g -> g.second.map { it.title } }
        )
        val tree = DocTree(listOf(folder("f", "Contracts"), folder("g", "Taxes", "f")))
        assertEquals("used at the top", listOf("Invoices", "Receipts", "Taxes", "Projects"), FolderName.offered(tree, null)[0].second.map { it.title })
        assertEquals("not here", "Contracts", FolderName.offered(tree, "f")[0].second.first().title)
        assertEquals(FolderName.TAXES, FolderName.ofIcon(FolderName.TAXES.icon))
        assertNull(FolderName.ofIcon(null))
    }
}
