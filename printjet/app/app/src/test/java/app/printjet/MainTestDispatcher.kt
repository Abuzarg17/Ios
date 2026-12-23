package app.printjet

import android.os.Handler
import android.os.Looper
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler

/**
 * Runs the effects of a screen on the main thread, as on a phone. With the dispatcher that
 * Compose's test rule uses by itself, an effect that waited for work on a background thread goes
 * on on that thread: it changes states while the main thread measures or reads them, and now and
 * then a tap or a result is lost.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainTestDispatcher : OpenTestDispatcher() {

    override val scheduler = TestCoroutineScheduler()

    /** Always: Compose asks when an effect begins to wait, on the main thread, and not when it goes on. */
    override fun isDispatchNeeded(context: CoroutineContext) = true

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) block.run() else Handler(Looper.getMainLooper()).post(block)
    }

    /**
     * The rule adds an interceptor of its own, which hands on to this dispatcher, but under a key
     * of its own: this one would stay beside it. Then only one of the two makes room for another
     * dispatcher, and what an effect does in Dispatchers.IO would run on the main thread.
     */
    override fun minusKey(key: CoroutineContext.Key<*>): CoroutineContext =
        if (key.javaClass.name.startsWith("androidx.compose.ui.test.ApplyingContinuationInterceptor")) EmptyCoroutineContext else super.minusKey(key)
}
