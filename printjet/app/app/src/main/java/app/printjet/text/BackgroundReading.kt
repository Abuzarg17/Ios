package app.printjet.text

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.printjet.PrintJobs
import app.printjet.PrintRunner
import app.printjet.UpdateChecker
import app.printjet.docscan.OcrScript
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.files.Library
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads the documents of My files that have no text yet, on the phone and while nothing else is
 * going on, so that they can be found by what is in them. Off until the user turns it on.
 */
object BackgroundReading {

    private const val NAME = "printjet-reading"
    private fun prefs(context: Context) = context.getSharedPreferences("printjet-text", 0)

    fun isOn(context: Context): Boolean = prefs(context).getBoolean("background", false)

    fun set(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("background", on).apply()
        if (on) wake(context) else WorkManager.getInstance(context).cancelUniqueWork(NAME)
    }

    /** PrintJet was left, or this was turned on: there may be something to read. */
    fun wake(context: Context) {
        if (!isOn(context)) return
        val request = OneTimeWorkRequestBuilder<ReadingWorker>()
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .setInitialDelay(10, TimeUnit.SECONDS)
            .build()
        // In place of one that waits: after a few tries in vain that can be for hours.
        WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
    }

    /** What isn't read yet, the newest first; nothing that is locked, in the Safe or in the bin. */
    internal fun waiting(library: Library): List<Doc> {
        val tree = library.tree
        return library.docs.value.filter { !it.isFolder && (it.kind == Kind.PDF || it.kind == Kind.PICTURE) && !tree.isPrivate(it) && !tree.isBinned(it) && DocText.known(library, it) == null }
            .sortedByDescending { it.changed }
    }
}

/** Page after page of one document after the other, as long as nothing else needs the phone. */
class ReadingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // Only the AI could read these, and it isn't asked without the user.
        if (Languages.of(applicationContext).needsAi) return@withContext Result.success()
        val library = Library.of(applicationContext)
        var problem = false
        for (one in BackgroundReading.waiting(library)) {
            try {
                if (!read(library, one)) problem = true
            } catch (e: Busy) {
                return@withContext Result.retry()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Locked with a password, damaged, or the reader isn't on the phone yet.
                Log.i("PrintJet", "not read in the background: ${e.javaClass.simpleName}")
                problem = true
            } catch (e: OutOfMemoryError) {
                problem = true
            }
        }
        if (problem && runAttemptCount < TRIES) Result.retry() else Result.success()
    }

    private class Busy : Exception()

    /** False if a page couldn't be read. */
    private suspend fun read(library: Library, doc: Doc): Boolean {
        val before = DocText.layout(library, doc).toMutableList()
        val pages = DocText.pages(
            applicationContext, library.fileOf(doc), OcrScript.wanted(applicationContext), before = before,
            onPage = { _, _ ->
                // Before each page: whether it may go on.
                if (!BackgroundReading.isOn(applicationContext)) throw CancellationException("turned off")
                if (UpdateChecker.foreground || ReadingService.active || PrintRunner.busy || PrintJobs.running) throw Busy()
            },
            onRead = { n, page ->
                while (before.size < maxOf(n + 1, doc.pages)) before += null
                before[n] = page
                DocText.keepLayout(library, doc, before)
            }
        )
        DocText.keepLayout(library, doc, pages)
        return pages.none { it == null }
    }

    private companion object {
        const val TRIES = 5
    }
}
