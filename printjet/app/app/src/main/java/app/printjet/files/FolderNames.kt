package app.printjet.files

/** Names that are offered for a new folder, each with a picture of its own (ui/FileDialogs.kt draws it). */
enum class FolderName(val title: String) {
    CONTRACTS("Contracts"),
    INVOICES("Invoices"),
    RECEIPTS("Receipts"),
    TAXES("Taxes"),
    PROJECTS("Projects"),
    CHEQUES("Cheques"),
    HEALTH("Health"),
    HOME("Home"),
    DOCUMENTS("Documents"),
    ASSIGNMENTS("Assignments"),
    PRESENTATIONS("Presentations"),
    MATERIALS("Materials"),
    TIMETABLES("Timetables");

    /** What such a folder has as its [Doc.icon]. */
    val icon: String get() = name.lowercase()

    companion object {
        fun ofIcon(icon: String?): FolderName? = entries.firstOrNull { it.icon == icon }

        /** The names under their headings, without those that a folder in [folder] already has. */
        fun offered(tree: DocTree, folder: String?): List<Pair<String, List<FolderName>>> = listOf(
            "Work" to listOf(CONTRACTS, INVOICES, RECEIPTS, TAXES, PROJECTS),
            "Personal" to listOf(CHEQUES, HEALTH, HOME, CONTRACTS, DOCUMENTS),
            "Education" to listOf(ASSIGNMENTS, PRESENTATIONS, MATERIALS, TIMETABLES)
        ).map { (group, names) -> group to names.filterNot { tree.isTaken(it.title, "", true, folder) } }.filter { it.second.isNotEmpty() }
    }
}

/** What the user may call a document or a folder. */
object NameRules {

    private const val FORBIDDEN = "\\/?%*|\"<>:"

    /** Why [name] can't be the name of this document or folder in [folder], as a sentence; null if it can. [except]: the one being renamed. */
    fun problem(name: String, extension: String, isFolder: Boolean, folder: String?, tree: DocTree, except: String? = null): String? = when {
        name.isBlank() -> "Enter a name."
        name.any { it in FORBIDDEN || it < ' ' } -> "A name can't have any of these: ${FORBIDDEN.toList().joinToString(" ")}"
        name.trim().startsWith(".") -> "A name can't start with a dot."
        Library.clean(name.trim()) != name.trim() -> "This name is too long."
        tree.isTaken(name.trim(), extension, isFolder, folder, except) -> if (isFolder) "There is already a folder with this name." else "There is already a file with this name."
        else -> null
    }
}
