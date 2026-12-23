package app.printjet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import android.widget.Toast
import app.printjet.files.Kind
import app.printjet.scan.ScanFiles
import app.printjet.scan.ScanImaging
import java.io.File

private const val TOO_MUCH = "This is more text than Android can copy at once. Copy a smaller part, or save it as a file."

/** More characters than this don't fit into Android's way from app to app (1 MB for everything). */
private const val MOST = 200_000

/** Android refuses very long texts, with exceptions of different types. */
private fun fits(copy: () -> Unit): Boolean = try {
    copy()
    true
} catch (e: RuntimeException) {
    Log.w("PrintJet", "not copied", e)
    false
}

/** Copies [text]; returns what to tell the user if that doesn't work. */
fun copyText(context: Context, text: String): String? {
    val done = fits { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text)) }
    if (!done) return TOO_MUCH
    // Android 13 shows by itself what was copied.
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Text copied", Toast.LENGTH_SHORT).show()
    return null
}

/** Shares [text] as a message, or as a file if it is too long for one. */
fun shareText(context: Context, text: String) {
    if (text.length > MOST) {
        val file = File(ScanImaging.sharedDir(context), "Text.txt").apply { writeText(text) }
        return ScanFiles.share(context, listOf(file), Kind.mime("txt"))
    }
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, "Share text"))
}
