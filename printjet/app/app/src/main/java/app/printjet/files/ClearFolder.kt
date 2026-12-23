package app.printjet.files

import java.io.File

private val clearing = Any()

/**
 * Deletes [folder] and all that is in it, one folder at a time: a tool that is left, its window that
 * closes and the next start can meet at the same one, and Kotlin's walk through a folder fails if
 * another thread deletes it meanwhile.
 */
fun clearFolder(folder: File) {
    synchronized(clearing) { folder.deleteRecursively() }
}
