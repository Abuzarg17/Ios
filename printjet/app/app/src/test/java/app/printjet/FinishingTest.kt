package app.printjet

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fix for documents left open when the person closed the screen while one was opening. */
class FinishingTest {
    /** Starts [step] (blocking) in a job, cancels the job while the step runs, then lets it finish. */
    private fun cancelDuring(step: suspend (block: () -> String) -> String): Boolean {
        val started = CompletableDeferred<Unit>()
        val go = CountDownLatch(1)
        var returned = false
        runBlocking {
            val job = launch(Dispatchers.Default) {
                step { started.complete(Unit); go.await(); "doc" }
                returned = true
            }
            started.await()
            job.cancel()
            go.countDown()
            job.join()
        }
        return returned
    }

    @Test fun aCancelledJobHandsWhatWasMadeToDiscard() {
        val discarded = AtomicReference<String?>(null)
        val returned = cancelDuring { block -> finishing(Dispatchers.IO, { d: String -> discarded.set(d) }, block) }
        assertEquals("doc", discarded.get())
        assertTrue("the job still stops", !returned)
    }

    @Test fun plainWithContextLosesIt() {
        // What the app did before: the finished result is thrown away and nothing closes it.
        var made: String? = null
        val returned = cancelDuring { block -> withContext(Dispatchers.IO) { block().also { made = it } } }
        assertEquals("doc", made)
        assertTrue(!returned)
    }

    @Test fun withoutCancellationTheResultComesBack() = runBlocking {
        val discarded = AtomicReference<String?>(null)
        assertEquals("doc", finishing(Dispatchers.IO, { d: String -> discarded.set(d) }) { "doc" })
        assertNull(discarded.get())
    }
}
