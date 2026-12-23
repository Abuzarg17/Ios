package app.printjet.ui

import android.net.Uri

/**
 * The page at which a document is left, for whoever shows it next: a tool starts at the page that
 * was being read, and the document opens at the page where a search found something. For the main
 * thread; used once, and forgotten when another file is opened first.
 */
object PageInView {

    private var left: Pair<Uri, Int>? = null

    /** [page] counts from 0. */
    fun leave(file: Uri, page: Int) {
        left = file to page
    }

    /** The page at which [file] was left just now, or 0. It may have fewer pages than that. */
    fun take(file: Uri?): Int = left.also { left = null }?.takeIf { it.first == file }?.second ?: 0
}
