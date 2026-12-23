package app.printjet

import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Runs blocking [block] on [context] and returns what it made, like withContext, but never loses
 * it. Blocking work can't be stopped half way, and withContext throws a finished result away when
 * the job was cancelled meanwhile (the person closed the screen or opened something else), which
 * left an open document and its cache folder behind. NonCancellable alone doesn't help: the result
 * still comes back to the cancelled job through a cancellable hand-over. Here what [block] made is
 * kept aside as well, and a job cancelled meanwhile hands it to [discard] (on [context]), then stops.
 */
internal suspend fun <T> finishing(context: CoroutineContext, discard: (T) -> Unit, block: () -> T): T {
    val made = AtomicReference<List<T>>(emptyList())
    suspend fun discardMade() = withContext(context + NonCancellable) {
        made.get().forEach { runCatching { discard(it) } }
    }
    val result = try {
        withContext(context + NonCancellable) { block().also { made.set(listOf(it)) } }
    } catch (e: CancellationException) {
        discardMade()
        throw e
    }
    if (!currentCoroutineContext().isActive) {
        discardMade()
        throw CancellationException("Cancelled while it was being made.")
    }
    return result
}
