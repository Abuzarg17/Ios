package app.printjet.imports

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Parcelable
import app.printjet.ui.Tool

/**
 * PrintJet's entries in the menus of other apps. Each but [PRINT] is an activity-alias in the
 * manifest, named after [alias], and first keeps the file in My files; then its [tool] opens.
 */
enum class Entry(private val alias: String?, val tool: Tool? = null) {
    /** PrintJet itself: the print screen. Nothing is kept. */
    PRINT(null),
    SAVE("Save"),
    SIGN("Sign", Tool.SIGN),
    TEXT("GetText", Tool.TEXT),
    EDIT("Edit", Tool.EDIT),
    CONVERT("Convert", Tool.CONVERT),
    ASK("Ask", Tool.ASK);

    val className: String get() = if (alias == null) "app.printjet.MainActivity" else "app.printjet.imports.$alias"

    companion object {
        /** All of them, for a share menu that PrintJet itself opens: what it shares is in PrintJet already. */
        fun components(context: Context): Array<ComponentName> = entries.map { ComponentName(context, it.className) }.toTypedArray()

        fun of(intent: Intent): Entry = intent.component?.className?.let { name -> entries.firstOrNull { it.className == name } } ?: PRINT
    }
}

/** What is to be kept in My files: chosen in PrintJet, or [foreign]: sent by another app, so the user is asked first. */
class Incoming(
    val files: List<Uri>,
    /** Text shared without a file: each becomes a text file. */
    val texts: List<String> = emptyList(),
    /** What the sender says the files are, where nothing else tells. */
    val type: String? = null,
    /** The folder of My files they go into; null: the top. */
    val folder: String? = null,
    val foreign: Boolean = false,
    val then: Entry = Entry.SAVE
) {
    companion object {
        /** What another app sent, or null if there is nothing in it that can be used. */
        fun of(intent: Intent): Incoming? {
            val files = filesOf(intent)
            val texts = if (intent.action !in SENDS) emptyList() else if (files.isEmpty()) textsOf(intent) else textsBeside(intent)
            if (files.isEmpty() && texts.isEmpty()) return null
            return Incoming(files, texts, intent.type, foreign = true, then = Entry.of(intent))
        }

        private val SENDS = setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)

        /**
         * The files of an intent from outside: the shared ones, or the opened one, or those in its
         * clip data. A shared text is no file: the picture that Chrome puts in the clip data of a
         * link is only for the share menu. Only what the sender's own app hands out (content:). A
         * file: address could point at PrintJet's own private files, which PrintJet can read and
         * the sender can't.
         */
        fun filesOf(intent: Intent): List<Uri> {
            fun clip() = intent.clip().mapNotNull { it.uri }
            fun handedOut(all: List<Uri>) = all.filter { it.scheme == ContentResolver.SCHEME_CONTENT }.distinct()
            return when (intent.action) {
                in SENDS -> handedOut(intent.streams()).ifEmpty { if (extraTexts(intent).isEmpty()) handedOut(clip()) else emptyList() }
                Intent.ACTION_VIEW, Intent.ACTION_EDIT -> handedOut(listOfNotNull(intent.data)).ifEmpty { handedOut(clip()) }
                else -> emptyList()
            }
        }

        private fun Intent.clip() = clipData?.let { c -> List(c.itemCount, c::getItemAt) }.orEmpty()

        private fun textsOf(intent: Intent): List<String> =
            extraTexts(intent).ifEmpty { intent.clip().mapNotNull { it.text?.toString() }.filter { it.isNotBlank() } }

        private fun extraTexts(intent: Intent): List<String> =
            (runCatching { intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT) }.getOrNull()?.map { it.toString() }
                ?: listOfNotNull(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())).filter { it.isNotBlank() }

        /** Texts shared as items of their own next to files. A text that comes with a file is its caption, and isn't kept. */
        private fun textsBeside(intent: Intent): List<String> =
            intent.clip().filter { it.uri == null }.mapNotNull { it.text?.toString() }.filter { it.isNotBlank() }

        /** EXTRA_STREAM, one or several, whatever the action says; something else in it is as good as nothing. */
        @Suppress("DEPRECATION")
        private fun Intent.streams(): List<Uri> {
            val key = Intent.EXTRA_STREAM
            val several = runCatching {
                (if (Build.VERSION.SDK_INT >= 33) getParcelableArrayListExtra(key, Uri::class.java) else getParcelableArrayListExtra<Parcelable>(key)).orEmpty().filterIsInstance<Uri>()
            }.getOrDefault(emptyList())
            return several.ifEmpty {
                listOfNotNull(runCatching { if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(key, Uri::class.java) else getParcelableExtra<Parcelable>(key) as? Uri }.getOrNull())
            }
        }
    }
}
