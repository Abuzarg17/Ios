package app.printjet

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** From the tap on Update to Android's answer: one download, one install, and the card says what is going on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateInstallTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val asked = AtomicInteger()
    private var file = "PK".toByteArray() + ByteArray(300_000) { it.toByte() }
    private val site = FakeHttpServer { asked.incrementAndGet(); FakeHttpServer.Response(200, file) }
    private val next = info(site.port)

    private fun info(port: Int) = UpdateInfo(BuildConfig.VERSION_CODE + 1, "9.9.9", "http://127.0.0.1:$port/p.apk", "")
    private fun kept() = File(app.cacheDir, "updates").listFiles().orEmpty().map { it.name }
    private fun sessions() = app.packageManager.packageInstaller.allSessions.map { it.sessionId }

    @Before
    fun setUp() {
        UpdateInstall.reset()
        UpdateInstall.patience = 60_000
        UpdateChecker.forget(app)
        UpdateChecker.foreground = true
    }

    @After
    fun tearDown() {
        site.close()
        UpdateInstall.reset()
        UpdateInstall.patience = 180_000
        UpdateChecker.foreground = false
    }

    private fun until(what: String, isTrue: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (!isTrue()) {
            assertTrue("$what; it is ${UpdateInstall.step.value}", System.nanoTime() < end)
            Thread.sleep(5)
        }
    }

    /** Taps Update, and waits until Android has it. */
    private fun install(): Int {
        val before = sessions()
        UpdateInstall.start(app, next)
        until("no session") { UpdateInstall.step.value == UpdateStep.Installing && sessions().any { it !in before } }
        return sessions().first { it !in before }
    }

    private fun answer(status: Int, session: Int, message: String? = null) = UpdateReceiver().onReceive(
        app,
        Intent(UpdateReceiver.ACTION).putExtra(PackageInstaller.EXTRA_STATUS, status)
            .putExtra(PackageInstaller.EXTRA_SESSION_ID, session).putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message)
    )

    @Test
    fun furtherTapsWhileAndroidInstallsDoNothing() {
        install()
        repeat(3) { UpdateInstall.start(app, next) }
        Thread.sleep(200)
        assertEquals(UpdateStep.Installing, UpdateInstall.step.value)
        assertEquals(1, asked.get())
        assertEquals(1, sessions().size)
    }

    @Test
    fun afterANoItIsNotDownloadedAgain() {
        answer(PackageInstaller.STATUS_FAILURE_ABORTED, install())
        assertTrue((UpdateInstall.step.value as UpdateStep.Failed).why.startsWith("The update wasn't installed"))
        install()
        assertEquals(1, asked.get())
    }

    @Test
    fun aFileThatAndroidRefusesIsDownloadedAgain() {
        answer(PackageInstaller.STATUS_FAILURE_INVALID, install(), "bad file")
        assertEquals(UpdateStep.Failed("Android didn't install the update: bad file"), UpdateInstall.step.value)
        assertEquals(emptyList<String>(), kept())
        install()
        assertEquals(2, asked.get())
    }

    @Test
    fun anAnswerAboutAnEarlierTryDoesntCount() {
        val first = install()
        answer(PackageInstaller.STATUS_PENDING_USER_ACTION, first)
        assertEquals(UpdateStep.Asking, UpdateInstall.step.value)
        install() // the question was swiped away
        answer(PackageInstaller.STATUS_FAILURE_ABORTED, first, "Session was abandoned")
        assertEquals(UpdateStep.Installing, UpdateInstall.step.value)
    }

    @Test
    fun withoutAnAnswerUpdateCanBeTappedAgain() {
        UpdateInstall.patience = 50
        UpdateInstall.start(app, next)
        until("still waiting") { UpdateInstall.step.value is UpdateStep.Failed }
        assertTrue((UpdateInstall.step.value as UpdateStep.Failed).why.startsWith("Android hasn't said"))
    }

    @Test
    fun halfAFileOrALoginPageIsNoUpdate() {
        file = "<html>Sign in to Wi-Fi</html>".toByteArray()
        UpdateInstall.start(app, next)
        until("a login page passed") { UpdateInstall.step.value is UpdateStep.Failed }
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { broken ->
            thread(isDaemon = true) {
                broken.accept().use { s ->
                    s.getInputStream().read(ByteArray(4096))
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 5000\r\nConnection: close\r\n\r\nPK and no more".toByteArray())
                }
            }
            UpdateInstall.start(app, info(broken.localPort))
            until("half a file passed") { (UpdateInstall.step.value as? UpdateStep.Failed)?.why?.contains("log in") == false }
        }
        assertTrue((UpdateInstall.step.value as UpdateStep.Failed).why.startsWith("The update couldn't be downloaded"))
        assertEquals(emptyList<String>(), kept().filter { it.endsWith(".apk") })
        assertEquals(0, sessions().size)
    }

    /** Installing closes PrintJet: not in front of somebody who opened it while the download ran. */
    @Test
    fun inTheBackgroundItWaitsIfPrintJetWasOpenedMeanwhile() {
        assertThrows(IllegalStateException::class.java) { UpdateInstall.quietly(app, next) { true } }
        assertEquals(0, sessions().size)
        assertEquals(1, kept().size)
        install()
        assertEquals(1, asked.get())
    }
}
