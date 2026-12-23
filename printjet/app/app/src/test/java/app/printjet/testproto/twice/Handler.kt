package app.printjet.testproto.twice

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler

/**
 * "twice:" addresses, for IppCancelTest: a connection that fails in disconnect() as the JDK's does when
 * Cancel print's thread disconnects it at the same moment. The JDK finds handlers by this name.
 */
class Handler : URLStreamHandler() {
    override fun openConnection(u: URL): URLConnection = object : HttpURLConnection(u) {
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getResponseCode() = 500
        override fun disconnect(): Unit = throw NullPointerException("closed by the other thread")
    }
}
