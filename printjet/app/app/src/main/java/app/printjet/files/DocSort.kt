package app.printjet.files

/** The order of a list of My files, as the sort sheet offers them. One choice counts for every folder. */
enum class DocSort(val title: String) {
    /** Only at the top: the documents of all folders, the last used first. To open one is to use it. */
    RECENT("Recent"),
    NAME_UP("Name, A to Z"),
    NAME_DOWN("Name, Z to A"),
    CREATED_NEW("Created, newest first"),
    CREATED_OLD("Created, oldest first"),
    SIZE_LARGE("Size, largest first"),
    SIZE_SMALL("Size, smallest first"),
    CUSTOM("Custom");

    /** [items] says how many things a folder holds, which is its size here. */
    fun of(docs: List<Doc>, items: (Doc) -> Int = { 0 }): List<Doc> = when (this) {
        RECENT -> docs.sortedByDescending { maxOf(it.changed, it.used) }
        NAME_UP -> byName(docs)
        NAME_DOWN -> byName(docs).asReversed()
        CREATED_NEW -> docs.sortedByDescending { it.created }
        CREATED_OLD -> docs.sortedBy { it.created }
        SIZE_LARGE -> bySize(docs, items, -1)
        SIZE_SMALL -> bySize(docs, items, 1)
        CUSTOM -> docs.sortedBy { it.place }
    }

    companion object {
        /** By the rules of the phone's language: "Übersicht" stands at U, "a" beside "A". */
        private fun byName(docs: List<Doc>): List<Doc> {
            val collator = java.text.Collator.getInstance()
            return docs.map { collator.getCollationKey(it.name) to it }.sortedWith(compareBy { it.first }).map { it.second }
        }

        /** The files, and after them the folders; what is as large as another goes by name. [sign] is -1 for the largest first. */
        private fun bySize(docs: List<Doc>, items: (Doc) -> Int, sign: Int): List<Doc> {
            val sizes = docs.associate { it.id to if (it.isFolder) items(it).toLong() else it.size }
            return byName(docs).sortedWith(compareBy<Doc> { it.isFolder }.thenBy { sign * sizes.getValue(it.id) })
        }
    }
}

/** The filter chips of My files, in their order; "All" is none of them. */
enum class DocFilter(val title: String, private val test: (Doc) -> Boolean) {
    STARRED("Starred", { it.starred }),
    SIGNED("Signed", { it.signed }),
    SHARED("Shared", { it.shared }),
    LARGE("Large", { it.scanned && it.pages >= LARGE_PAGES }),
    OTHER("Other formats", { d -> !d.scanned && d.extension != "pdf" && listOf(WORD, EXCEL, SLIDES, PLAIN).none { d.extension in it } }),
    PDF("PDF", { it.extension == "pdf" && !it.scanned }),
    DOC("DOC", { it.extension in WORD }),
    XLS("XLS", { it.extension in EXCEL }),
    PPT("PPT", { it.extension in SLIDES }),
    TXT("TXT", { it.extension in PLAIN });

    fun fits(doc: Doc): Boolean = !doc.isFolder && test(doc)
}

/** From how many pages on a scan is large. */
private const val LARGE_PAGES = 20
private val WORD = setOf("doc", "docx")
private val EXCEL = setOf("xls", "xlsx", "csv")
private val SLIDES = setOf("ppt", "pptx", "pps", "pot")
private val PLAIN = setOf("txt")

/** A document is listed if it fits any of the chosen filters. */
fun List<DocFilter>.fit(doc: Doc): Boolean = !doc.isFolder && (isEmpty() || any { it.fits(doc) })

/** After a tap on a chip: chosen or not any more, in the order they were chosen. None left is "All". */
fun List<DocFilter>.toggled(filter: DocFilter): List<DocFilter> = if (filter in this) this - filter else this + filter

/** The chips as they stand after "All": the chosen ones first. */
fun List<DocFilter>.chips(): List<DocFilter> = this + (DocFilter.entries - toSet())
