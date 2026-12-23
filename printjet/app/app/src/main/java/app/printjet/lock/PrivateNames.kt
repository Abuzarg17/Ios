package app.printjet.lock

import android.app.NotificationManager
import android.content.Context
import app.printjet.JobNotifications
import app.printjet.JobStage
import app.printjet.ManualDuplex
import app.printjet.PendingBacks
import app.printjet.PrintDocument
import app.printjet.PrintJobs
import app.printjet.PrintStore
import app.printjet.files.Doc
import app.printjet.files.DocTree
import app.printjet.files.Library
import app.printjet.widget.PrinterWidgets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

const val LOCKED_DOCUMENT = "Locked document"

/** What PrintJet adds to the name of a document made from another: "(signed)", "(1)", "page 3", ", pages 2-4", ", 5 pages", and an extension. */
private val ENDING = Regex("( \\([^()]*\\)|,? pages? \\d+(-\\d+)?|,? \\d+ pages|\\.[A-Za-z0-9]{1,5})*")

/**
 * [title] without the name of a private document, or of a file made from one. Only for a title of
 * which nothing else is known; else see [jobTitle].
 */
fun DocTree.publicTitle(title: String): String {
    return if (privateNamed(title).isNotEmpty()) LOCKED_DOCUMENT else title
}

/** The private documents that [title] may be the name of, or of a file made from one. */
private fun DocTree.privateNamed(title: String): List<Doc> =
    docs.filter { d -> !d.isFolder && title.startsWith(d.name, ignoreCase = true) && ENDING.matches(title.substring(d.name.length)) && isPrivate(d) }

/**
 * What [doc] is called outside the print screen: in notifications, the widget, the list of jobs
 * and at the printer. The files it was made from decide, not its name.
 */
fun DocTree.jobTitle(doc: PrintDocument): String =
    if (doc.isPrivate || isPrivateJob(doc.title, doc.from.map { it.id })) LOCKED_DOCUMENT else doc.title

/** Whether the document of a job may not be named. [from]: what of My files it was made from; not known if empty. */
private fun DocTree.isPrivateJob(title: String, from: List<String>): Boolean = title != LOCKED_DOCUMENT &&
    if (from.isEmpty()) publicTitle(title) != title else from.any { id -> this[id]?.let(::isPrivate) == true }

/** Whether side 2 that waits is of a private document: it was one when side 1 was printed (its title says so), or is one now. */
fun DocTree.isPrivate(backs: PendingBacks): Boolean = backs.title == LOCKED_DOCUMENT || isPrivateJob(backs.title, backs.from)

/** Those of the documents [ids] whose PIN has to be entered before what was made from them shows or prints. */
fun DocTree.privateOnes(ids: Collection<String>): List<Doc> = ids.distinct().mapNotNull { this[it] }.filter(::isPrivate)

/** Those whose PIN side 2 that waits needs. Which documents it was made from an older PrintJet didn't note: then the name says it. */
fun DocTree.privateOnes(backs: PendingBacks): List<Doc> = if (backs.from.isEmpty()) privateNamed(backs.title) else privateOnes(backs.from)

/**
 * Takes the names of private documents out of what earlier jobs have left in Activity, on the Home
 * Screen and among the notifications: whenever a document gets a PIN or goes into the Safe, and when a job
 * ends. Never returns.
 */
suspend fun hidePrivateNames(context: Context, library: Library): Unit = withContext(Dispatchers.IO) {
    val ended = PrintJobs.state.map { it?.stage is JobStage.Done || it?.stage is JobStage.TurnOver }.distinctUntilChanged()
    combine(library.docs, ended) { docs, _ -> DocTree(docs) }.collectLatest { tree ->
        // The service tells about a job that has ended just after it has.
        delay(500)
        PrintStore(context).hideNames { tree.isPrivateJob(it.title, it.from) }
        PrinterWidgets.forgetJob(context) { s ->
            val title = s.jobTitle
            // A line from an older PrintJet: only its words are known.
            if (title == null) tree.docs.any { !it.isFolder && s.job.orEmpty().contains(it.name, ignoreCase = true) && tree.isPrivate(it) } else tree.isPrivateJob(title, s.jobFrom)
        }
        val notifications = context.getSystemService(NotificationManager::class.java)
        val shown = notifications.activeNotifications.firstOrNull { it.id == JobNotifications.ID_RESULT }
        // Side 2 still waits: that one stays, without the name.
        val waiting = ManualDuplex.current(context)
        if (waiting != null) {
            if (tree.isPrivateJob(waiting.title, waiting.from)) {
                // Without the name nobody could tell any more whose PIN it needs.
                val new = waiting.copy(title = LOCKED_DOCUMENT, from = waiting.from.ifEmpty { tree.privateOnes(waiting).map { it.id } })
                // Printed or skipped meanwhile: it doesn't come back.
                if (ManualDuplex.replace(context, new) && shown != null) notifications.notify(JobNotifications.ID_RESULT, JobNotifications.turnOver(context, new))
            }
        } else shown?.notification?.extras?.run {
            val title = getString(JobNotifications.EXTRA_JOB_TITLE) ?: return@run
            if (tree.isPrivateJob(title, getStringArray(JobNotifications.EXTRA_JOB_FROM).orEmpty().toList())) notifications.cancel(JobNotifications.ID_RESULT)
        }
    }
}
