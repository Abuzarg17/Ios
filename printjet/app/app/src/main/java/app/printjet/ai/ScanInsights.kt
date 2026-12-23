package app.printjet.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.docscan.OcrScript
import app.printjet.text.DocText
import app.printjet.text.TextPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * After a scan is kept: its name and its dates by AI, as far as they are switched on. The text is
 * read on the phone; at most its first [MOST] letters are sent. It is tried five times when the
 * connection breaks; anything else ends it without a word, and the document stays as it is.
 */
class ScanInsights(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val library = Library.of(applicationContext)
    private val id = inputData.getString(DOC).orEmpty()

    /** The document, if it may be sent now. Asked before each question: a PIN or the bin may have come meanwhile. */
    private fun doc(): Doc? = library.tree[id]?.takeIf { !library.tree.isPrivate(it) && !library.tree.isBinned(it) }

    /** To be named, unless the user has done it, or an earlier try. */
    private fun toName(): Doc? = doc()?.takeIf { SmartNames.isOn(applicationContext) && it.name == inputData.getString(NAME) }

    private fun toDate(): Doc? = doc()?.takeIf { DocDates.isOn(applicationContext) && !DocDates.isDone(library, it) }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        toName()?.let { SmartNames.begin(id, it.name) }
        // Stopped by Android, it starts again: then the name is still to come.
        val result = look()
        if (result != Result.retry()) SmartNames.end(id)
        result
    }

    private suspend fun look(): Result {
        val doc = toName() ?: toDate() ?: return Result.success()
        return try {
            val text = beginning(doc)
            if (text.none(Char::isLetterOrDigit) || isIdentity(text)) return Result.success()
            toName()?.let { SmartNames.name(library, it, text) }
            SmartNames.end(id)
            toDate()?.let { DocDates.find(library, it, text) }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AiException) {
            if (e.retry && runAttemptCount + 1 < TRIES) Result.retry() else Result.success()
        } catch (e: Exception) {
            Log.i("PrintJet", "scan not looked at: ${e.javaClass.simpleName}")
            Result.success()
        } catch (e: OutOfMemoryError) {
            Result.success()
        }
    }

    /** As many pages as it takes for [MOST] letters; none is read twice. */
    private suspend fun beginning(doc: Doc): String {
        DocText.known(library, doc)?.let { return it.joinToString("\n").trim().take(MOST) }
        var most = 1
        var read = emptyList<TextPage?>()
        while (true) {
            read = DocText.pages(applicationContext, library.fileOf(library.tree[id] ?: doc), OcrScript.wanted(applicationContext), most, read)
            val text = read.joinToString("\n") { it?.text.orEmpty() }.trim()
            if (text.length >= MOST || most >= doc.pages) return text.take(MOST)
            most *= 2
        }
    }

    companion object {
        const val MOST = 1000
        private const val TRIES = 5
        private const val DOC = "doc"
        private const val NAME = "name"

        /** A new scan was kept as [doc]. Without a connection nothing starts. */
        fun start(context: Context, doc: Doc) {
            if (!SmartNames.isOn(context) && !DocDates.isOn(context)) return
            if (doc.kind != Kind.PDF && doc.kind != Kind.PICTURE || !isOnline(context)) return
            val request = OneTimeWorkRequestBuilder<ScanInsights>()
                .setInputData(workDataOf(DOC to doc.id, NAME to doc.name))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            if (SmartNames.isOn(context)) SmartNames.begin(doc.id, doc.name)
            WorkManager.getInstance(context).enqueueUniqueWork(work(doc.id), ExistingWorkPolicy.REPLACE, request)
        }

        private fun work(doc: String) = "printjet-insights-$doc"

        /** Waits until nothing is looked for in this document any more. */
        suspend fun awaitEnd(context: Context, doc: String) {
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(work(doc)).first { all -> all.all { it.state.isFinished } }
        }

        private fun isOnline(context: Context): Boolean {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }

        /**
         * A passport, ID card or driving licence: nothing of it is sent. Known by the lines for
         * machines at its foot, or by its title among the first words.
         */
        internal fun isIdentity(text: String): Boolean =
            text.lines().any { l -> l.replace(" ", "").let { it.length >= 28 && "<<" in it && it.all { c -> c in 'A'..'Z' || c in '0'..'9' || c == '<' } } } ||
                IDENTITY.containsMatchIn(text.take(200))

        private val IDENTITY = Regex(
            "\\b(passport|passeport|reisepass|pasaporte|passaporto|identity card|personalausweis|carte nationale d.identit|driving licen[cs]e|driver.?s licen[cs]e|f\u00FChrerschein|aadhaar)",
            RegexOption.IGNORE_CASE
        )
    }
}
