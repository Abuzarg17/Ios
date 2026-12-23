package app.printjet.pdftools

import android.content.Context
import app.printjet.pages.EditPage
import app.printjet.pages.PageFile
import app.printjet.pages.PagesEdit
import java.io.File

/**
 * Merging and splitting PDFs that may have PrintJet's own numbers, footer or watermark on their
 * pages: these are made anew, so that they are right in the new files. The files given stay as
 * they are. Blocking: call off the main thread, after PdfTools.init. `next` is called before each
 * file; what it throws stops the work.
 */
object MergeSplit {

    /**
     * All pages of [files], in order, as one PDF. The first file decides what stands on them: its
     * numbers count on through the others, and its footer and watermark go on their pages, too. What
     * they had of that comes off, also if the first has none of it. Only if the pages of the first
     * differ in their watermarks do the others keep theirs.
     */
    fun merge(context: Context, files: List<File>, out: File, next: () -> Unit = {}) {
        if (files.none(PageFile::isDressed)) return PdfTools.merge(files, out, next)
        val work = File("${out.path}.work").apply { mkdirs() }
        try {
            // Reading takes numbers and the like off a file, so it reads copies.
            val copies = files.mapIndexed { i, file ->
                next()
                file.copyTo(File(work, "$i.pdf"), overwrite = true)
            }
            val first = PageFile.read(copies[0])
            val others = copies.drop(1).map { copy ->
                next()
                val found = PageFile.read(copy, unmark = !first.mixed)
                if (first.mark != null) {
                    val marked = File(work, "marked.pdf")
                    PdfStamp.watermark(context, copy, marked, first.mark)
                    check(marked.renameTo(copy)) { "The phone may be full." }
                }
                found
            }
            val all = File(work, "all.pdf")
            PdfTools.merge(copies, all, next)
            // Backgrounds belong to their pages.
            val pages = (listOf(first) + others).flatMap { f -> f.parts.mapIndexed { i, part -> part to f.backs[i] } }
                .mapIndexed { i, (part, back) -> EditPage(i.toLong(), part.copy(file = all, index = i), back = back) }
            PageFile.write(context, PagesEdit(all, pages, first.numbering, first.footer), out)
        } finally {
            work.deleteRecursively()
        }
    }

    /** One PDF for each group of pages (0-based) of [from], into [out], as PdfTools.extract makes them; the numbers begin anew in each. */
    fun split(context: Context, from: File, groups: List<List<Int>>, out: List<File>, next: () -> Unit = {}) {
        if (!PageFile.isDressed(from)) return PdfTools.extract(from, groups, out, next)
        val work = File("${out.first().path}.work").apply { mkdirs() }
        try {
            val copy = from.copyTo(File(work, "whole.pdf"), overwrite = true)
            val found = PageFile.read(copy)
            // A background and a watermark stay on their pages as they are.
            if (found.numbering == null && found.footer == null) return PdfTools.extract(from, groups, out, next)
            val pages = found.parts.mapIndexed { i, part -> EditPage(i.toLong(), part, back = found.backs[i]) }
            PageFile.parts(context, PagesEdit(copy, pages, found.numbering, found.footer), groups.map { g -> g.map(Int::toLong).toSet() }, out, next)
        } finally {
            work.deleteRecursively()
        }
    }
}
