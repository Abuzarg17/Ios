package app.printjet

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Runs [block] while every thread of Dispatchers.IO or Default is taken: what is handed to it now
 * waits until [block] is over, however fast the machine is. Those of IO are taken in turn, so
 * what it was given before is done when [block] begins.
 */
fun CoroutineDispatcher.whileTaken(block: () -> Unit) {
    val all = maxOf(if (this === Dispatchers.IO) 64 else 2, Runtime.getRuntime().availableProcessors())
    val taken = CountDownLatch(all)
    val go = CountDownLatch(1)
    val scope = CoroutineScope(this)
    repeat(all) { scope.launch { taken.countDown(); go.await() } }
    try {
        check(taken.await(60, TimeUnit.SECONDS)) { "Something else keeps them busy." }
        block()
    } finally {
        go.countDown()
    }
}
