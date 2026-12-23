package app.printjet

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun relativeApkPathResolvesAgainstTheSite() {
        val u = UpdateChecker.parse("""{"versionCode":5,"versionName":"0.3.0","apk":"printjet-0.3.0.apk","notes":"SNMP discovery"}""")
        assertEquals(5, u.versionCode)
        assertEquals("0.3.0", u.versionName)
        assertEquals("${UpdateChecker.SITE}/printjet-0.3.0.apk", u.apkUrl)
        assertEquals("SNMP discovery", u.notes)
    }

    @Test
    fun absoluteHttpsApkUrlIsKept() {
        val u = UpdateChecker.parse("""{"versionCode":6,"versionName":"0.4.0","apk":"https://example.org/p.apk"}""")
        assertEquals("https://example.org/p.apk", u.apkUrl)
        assertEquals("", u.notes)
    }
}
