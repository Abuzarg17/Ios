package app.printjet.ai

import java.net.ServerSocket
import java.net.SocketTimeoutException
import org.json.JSONObject
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClaudeStopTest {

    /** Cancelled while the picture was still being made: it stays on the phone. */
    @Test
    fun whatWasStoppedBeforeItBeganSendsNothing() {
        ServerSocket(0).use { server ->
            server.soTimeout = 500
            val claude = Claude("key", "http://127.0.0.1:${server.localPort}", pause = {})
            claude.stop()
            // Without an answer the client would wait for minutes: it runs beside this test.
            var answer: JSONObject? = JSONObject()
            val asking = Thread { answer = claude.extract("What is it?", emptyList(), JSONObject()) }.apply { isDaemon = true; start() }
            assertThrows("nobody called", SocketTimeoutException::class.java) { server.accept() }
            asking.join(1000)
            assertNull(answer)
        }
    }
}
