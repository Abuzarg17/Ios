package app.printjet

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How far an update is, for the card on Home. */
sealed interface UpdateStep {
    data object Idle : UpdateStep
    data class Downloading(val percent: Int) : UpdateStep

    /** Android has it, and says nothing until it is done. PrintJet closes then. */
    data object Installing : UpdateStep

    /** Android wants a yes: its question is on the screen, or was. */
    data object Asking : UpdateStep
    data class Failed(val why: String) : UpdateStep
}

/**
 * Downloads and installs an update, one at a time. It doesn't belong to the screen: leaving Home
 * mustn't stop it, and coming back mustn't look as if nothing had happened. Until 0.11.4 the card
 * said "Update" again as soon as the download was done, while Android was still installing; each
 * further tap threw the download away and began anew.
 */
object UpdateInstall {

    private const val TAG = "PrintJet"

    /** How long Android may take to answer. */
    internal var patience = 180_000L

    private val state = MutableStateFlow<UpdateStep>(UpdateStep.Idle)
    val step: StateFlow<UpdateStep> = state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The session that counts; answers about an earlier one don't. */
    @Volatile
    private var session: Int? = null

    val isBusy: Boolean get() = state.value.let { it is UpdateStep.Downloading || it == UpdateStep.Installing }

    /** The user tapped Update. Nothing happens while one is on its way. */
    @Synchronized
    fun start(context: Context, info: UpdateInfo) {
        if (isBusy) return
        state.value = UpdateStep.Downloading(0)
        val app = context.applicationContext
        scope.launch {
            try {
                run(app, info) {
                    UpdateChecker.setInstalling(app, info)
                    UpdateNotifications.cancelReady(app)
                    state.value = UpdateStep.Installing
                }
            } catch (e: Exception) {
                Log.w(TAG, "update failed", e)
                val what = if (state.value is UpdateStep.Downloading) "The update couldn't be downloaded" else "The update couldn't be installed"
                state.value = UpdateStep.Failed("$what: ${e.message ?: e.javaClass.simpleName}")
                return@launch
            }
            if (withTimeoutOrNull(patience) { state.first { it != UpdateStep.Installing } } == null) {
                state.compareAndSet(UpdateStep.Installing, UpdateStep.Failed("Android hasn't said whether it installed the update. Tap Update to try again."))
            }
        }
    }

    /** For [UpdateWorker]. Blocking. The download takes a while: if PrintJet [isUsed] by then, it throws, and the file is kept. */
    fun quietly(context: Context, info: UpdateInfo, isUsed: () -> Boolean) =
        run(context, info) { check(!isUsed()) { "PrintJet is being used again" } }

    private val turn = Any()

    private fun run(context: Context, info: UpdateInfo, before: () -> Unit) = synchronized(turn) {
        val apk = UpdateChecker.download(context, info) { p -> state.update { if (it is UpdateStep.Downloading) UpdateStep.Downloading(p) else it } }
        before()
        UpdateChecker.installSession(context, apk) { session = it }
    }

    /** Whether an answer about session [id] is still of interest; -1 if Android didn't say which one it means. */
    fun counts(id: Int): Boolean = session.let { it == null || id == -1 || id == it }

    /** What Android answered. */
    fun answered(step: UpdateStep) {
        state.value = step
    }

    internal fun reset() {
        state.value = UpdateStep.Idle
        session = null
    }
}
