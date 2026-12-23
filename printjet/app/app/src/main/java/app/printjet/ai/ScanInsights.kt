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
import java.text.Normalizer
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
            // Of a passport the lines for machines may stand behind what would be sent.
            val read = beginning(doc)
            if (isIdentity(read)) return Result.success()
            val text = read.take(MOST)
            if (text.none(Char::isLetterOrDigit)) return Result.success()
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

    /** The first pages, whole, as many as it takes for [MOST] letters; none is read twice. */
    private suspend fun beginning(doc: Doc): String {
        DocText.known(library, doc)?.let { return first(it) }
        var most = 1
        var read = emptyList<TextPage?>()
        while (true) {
            read = DocText.pages(applicationContext, library.fileOf(library.tree[id] ?: doc), OcrScript.wanted(applicationContext), most, read)
            val text = first(read.map { it?.text.orEmpty() })
            if (text.length >= MOST || most >= doc.pages) return text
            most *= 2
        }
    }

    private fun first(pages: List<String>): String {
        val text = StringBuilder()
        for (page in pages) {
            if (text.trim().length >= MOST) break
            text.append(page).append('\n')
        }
        return text.trim().toString()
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
        internal fun isIdentity(text: String): Boolean {
            val first = Normalizer.normalize(text.take(400), Normalizer.Form.NFC).take(200)
            return text.lines().any(::isForMachines) || TITLES.containsMatchIn(first) || first.lines().any { OTHER_TITLES.matches(it.trim()) }
        }

        /** "P<UTOERIKSSON<<ANNA<MARIA<<<<", also if only a piece of it was read, or some letters wrongly. */
        private fun isForMachines(line: String): Boolean {
            val l = line.filterNot(Char::isWhitespace).replace("\u00AB", "<<").replace('\u2039', '<')
            val clean = l.all { it in 'A'..'Z' || it in '0'..'9' || it == '<' }
            return clean && (l.length >= 28 && "<<" in l || CODE.containsMatchIn(l)) || l.count { it == '<' } >= 6 && '>' !in l
        }

        /** The kind of paper and its country begin the first of these lines. */
        private val CODE = Regex("^[ACIPV][A-Z0-9]?<[A-Z0-9<]{8}")

        private val TITLES = Regex(
            listOf(
                "passport", "passeport", "reisepass", "pasaporte", "passaporto", "passaporte", "paspoort",
                "(identi(ty|fication)|(national|resident)\\s*id)\\s*card", "emirates\\s*id", "personalausweis", "identit(\u00E4|ae)tskarte", "identiteitskaart", "carte\\s*(nationale\\s*)?d.{1,2}identit",
                "carta\\s*d.{1,2}identit", "carteira\\s*de\\s*identidade", "cart.o\\s*de\\s*cidad", "(documento|carn(e|\u00E9)|c(e|\u00E9)dula|tarjeta)\\s*(nacional\\s*)?de\\s*(identidad|ciudadan)", "aadhaar",
                "driv(ing|er)(.?s)?\\s*licen[cs]e", "f(\u00FC|ue)hrerschein", "permis\\s*de\\s*conduire", "patente\\s*di\\s*guida", "(permiso|licencia)\\s*de\\s*conduc", "rijbewijs",
                "carta\\s*de\\s*condu", "carteira\\s*nacional\\s*de\\s*habilita", "residen(ce|t)\\s*permit", "permanent\\s*resident", "aufenthaltstitel", "titre\\s*de\\s*s(e|\u00E9)jour", "carte\\s*de\\s*(s(e|\u00E9)jour|r(e|\u00E9)sident)", "permesso\\s*di\\s*soggiorno", "(permiso|tarjeta)\\s*de\\s*residencia", "verblijfstitel", "verblijfsvergunning"
            ).joinToString("|", "\\b(", ")"),
            RegexOption.IGNORE_CASE
        )

        /** In the other scripts that the phone reads: a line with little else. These words have no gaps around them that would tell a title from a sentence. */
        private val OTHER_TITLES = Regex(
            ".{0,12}(\u62A4\u7167|\u8B77\u7167|\u8EAB\u4EFD\u8BC1|\u8EAB\u4EFD\u8B49|\u516C\u6C11\u8EAB\u4EFD\u53F7\u7801|\u9A7E\u9A76\u8BC1|\u99D5\u99DB\u57F7\u7167|\u65C5\u5238|\u904B\u8EE2\u514D\u8A31\u8A3C|\u5728\u7559\u30AB\u30FC\u30C9|\u500B\u4EBA\u756A\u53F7\u30AB\u30FC\u30C9|\u901A\u884C\u8BC1|\u901A\u884C\u8B49|" +
                "\uC5EC\uAD8C|\uC8FC\uBBFC\uB4F1\uB85D\uC99D|\uC6B4\uC804\uBA74\uD5C8\uC99D|\uC678\uAD6D\uC778\uB4F1\uB85D\uC99D|\u092A\u093E\u0938\u092A\u094B\u0930\u094D\u091F|\u0906\u0927\u093E\u0930|\u092A\u0939\u091A\u093E\u0928 \u092A\u0924\u094D\u0930|\u0921\u094D\u0930\u093E\u0907\u0935\u093F\u0902\u0917 \u0932\u093E\u0907\u0938\u0947\u0902\u0938).{0,20}"
        )
    }
}
