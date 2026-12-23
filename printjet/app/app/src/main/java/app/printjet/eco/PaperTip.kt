package app.printjet.eco

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.printjet.ai.AiException
import app.printjet.ai.Claude
import app.printjet.files.AutoFolder
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.pdftools.LockedPdfException
import app.printjet.text.DocText
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What to do with the paper once a document is scanned. */
sealed interface Advice {
    val title: String
    val line: String

    data object Recycle : Advice {
        override val title = "Recycle the paper now"
        override val line = "Nobody is likely to ask for it."
    }

    data object Discard : Advice {
        override val title = "Throw the paper away when you like"
        override val line = "The digital copy is enough. Shred it first if it holds private details."
    }

    data class Keep(val years: Int) : Advice {
        override val title = if (years == 1) "Keep the paper for 1 year" else "Keep the paper for $years years"
        override val line = "After that the digital copy should do."
    }

    data object Forever : Advice {
        override val title = "Keep the paper for good"
        override val line = "The original may be asked for, and it can be hard to replace."
    }
}

/** [why] is the AI's own sentence. */
data class PaperTip(val name: String, val advice: Advice, val why: String)

/**
 * Whether to keep the paper of a document: a guess by Claude from the first words of it, only
 * when the user asks. Never for ID cards and passports.
 */
class PaperTipModel(private val app: Application) : AndroidViewModel(app) {

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy
    private val _tip = MutableStateFlow<PaperTip?>(null)
    val tip: StateFlow<PaperTip?> = _tip
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem

    /** Copies of documents from other apps, while they are read. */
    private val dir = File(app.cacheDir, "papertip")

    init {
        // One left by an earlier run: Android closed PrintJet meanwhile.
        dir.deleteRecursively()
    }

    private var job: Job? = null

    /** The running question: one that was stopped mustn't end the busy state of the next. */
    private var asking: Any? = null

    @Volatile
    private var claude: Claude? = null

    fun ask(uri: Uri) {
        stop()
        clear()
        val me = Any()
        asking = me
        _busy.value = true
        job = viewModelScope.launch {
            try {
                _tip.value = find(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // One that was stopped fails in one way or another.
                if (asking === me) _problem.value = sentence(e)
            } finally {
                if (asking === me) _busy.value = false
            }
        }
    }

    private fun sentence(e: Throwable): String = when {
        e is LockedPdfException -> "This PDF has a password. Save it without one first."
        e is OutOfMemoryError -> "This file is too big for this phone."
        // Google's reader, whose messages are not for the user.
        e is ExecutionException || e is TimeoutException -> "The text couldn't be read. If this is the first time, the reader may still be downloading; try again shortly."
        // Our own reasons are sentences.
        e is IllegalStateException || e is AiException -> e.message?.takeIf { it.endsWith(".") } ?: "This document can't be read."
        else -> "This document can't be read."
    }

    /** Ends a running question; its answer is dropped. */
    fun stop() {
        asking = null
        job?.cancel()
        job = null
        claude?.stop()
        _busy.value = false
    }

    fun clear() {
        _tip.value = null
        _problem.value = null
    }

    override fun onCleared() {
        claude?.stop()
    }

    private suspend fun find(uri: Uri): PaperTip {
        val library = Library.of(app)
        val doc = library.docAt(uri)
        val folders = doc?.let { library.tree.around(it).map(library::autoOf) }.orEmpty()
        check(AutoFolder.ID_CARDS !in folders && AutoFolder.PASSPORTS !in folders) { "Always keep ID cards and passports. PrintJet doesn't send them to the AI." }
        val name = doc?.fileName ?: withContext(Dispatchers.IO) { nameOf(uri) }
        val pages = doc?.let { withContext(Dispatchers.IO) { DocText.known(library, it) } } ?: read(uri, name)
        val words = pages.joinToString("\n").trim().take(MOST)
        check(words.isNotEmpty()) { "There is no text in this document to go by." }
        val answer = runInterruptible(Dispatchers.IO) {
            Claude.create().also { claude = it }.extract(PROMPT.format(Locale.getDefault().country.ifEmpty { "unknown" }) + words, emptyList(), SCHEMA)
        } ?: throw CancellationException()
        val advice = when (answer.getString("advice")) {
            "recycle" -> Advice.Recycle
            "keep_years" -> if (answer.isNull("years") || answer.getInt("years") < 1) Advice.Forever else Advice.Keep(answer.getInt("years"))
            "keep_forever" -> Advice.Forever
            else -> Advice.Discard
        }
        return PaperTip(name.substringBeforeLast('.'), advice, answer.getString("reason").trim())
    }

    /** The first pages. What comes from another app is copied: the reader needs a file with its extension. */
    private suspend fun read(uri: Uri, name: String): List<String> = withContext(Dispatchers.IO) {
        val extension = name.substringAfterLast('.', "")
        check(DocText.has(Kind.of(extension))) { "PrintJet can't read the text of this kind of file." }
        if (uri.scheme == "file") return@withContext DocText.read(app, File(checkNotNull(uri.path)), most = 2)
        val copy = File.createTempFile("paper", ".$extension", dir.apply { mkdirs() })
        try {
            (app.contentResolver.openInputStream(uri) ?: throw IOException()).use { i -> copy.outputStream().use { i.copyTo(it) } }
            DocText.read(app, copy, most = 2)
        } finally {
            copy.delete()
        }
    }

    /** With an extension, also when the other app gives none. */
    private fun nameOf(uri: Uri): String {
        val name = runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        if (Kind.of(name.substringAfterLast('.', "")) != Kind.OTHER) return name
        return MimeTypeMap.getSingleton().getExtensionFromMimeType(app.contentResolver.getType(uri))?.let { "$name.$it" } ?: name
    }

    companion object {
        /** Enough to tell what a document is. */
        const val MOST = 3000

        private const val ON = "tips"

        private fun prefs(context: Context) = context.getSharedPreferences("printjet-eco", Context.MODE_PRIVATE)

        /** Only in builds with AI, and while it isn't switched off in Settings. */
        fun on(context: Context): Boolean = Claude.available && prefs(context).getBoolean(ON, true)

        fun turn(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ON, on).apply()

        private const val PROMPT =
            "Somebody has scanned a paper document and wonders what to do with the paper. Country of their phone: %s. " +
                "Choose one: recycle (junk mail, notes, anything of no further use), discard (worth having, but the digital copy is enough), " +
                "keep_years with a number of years (tax papers, invoices, guarantees and other papers with a period during which the original can matter), " +
                "or keep_forever (certificates, deeds, wills, identity papers, contracts that still run and other originals that are hard to replace). " +
                "Be careful: when in doubt, choose to keep. Give one short sentence as the reason, in plain English. The document begins:\n\n"

        private val SCHEMA = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put("required", JSONArray(listOf("advice", "years", "reason")))
            .put(
                "properties", JSONObject()
                    .put("advice", JSONObject().put("type", "string").put("enum", JSONArray(listOf("recycle", "discard", "keep_years", "keep_forever"))))
                    .put("years", JSONObject().put("type", JSONArray(listOf("integer", "null"))))
                    .put("reason", JSONObject().put("type", "string"))
            )
    }
}
