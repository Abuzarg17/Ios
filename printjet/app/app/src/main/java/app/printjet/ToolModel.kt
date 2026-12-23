package app.printjet

import android.net.Uri
import app.printjet.ui.Shortcut

/** What every tool's view model can do, whatever the tool is (see ui/Tools.kt). */
interface ToolModel {
    /**
     * Starts with these files: from My files, from another tool or from another app. [shortcut]
     * is the part of the tool that was asked for; with one, [files] may be empty, and the tool
     * asks for a file and then goes straight there.
     */
    fun open(files: List<Uri>, shortcut: Shortcut? = null)

    /** The tool was left: its own copies of the files go. */
    fun close()

    /**
     * Closing the tool now would lose something. Its screen asks about that on Back; what a widget,
     * a tile or a shared link asks for opens over it (Tools.makeRoom).
     */
    val losesWork: Boolean get() = false
}
