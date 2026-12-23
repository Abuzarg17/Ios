package app.printjet.lock

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.printjet.FlipEdge
import app.printjet.JobOptions
import app.printjet.ManualDuplex
import app.printjet.PendingBacks
import app.printjet.R
import app.printjet.files.Library
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/** What of a private document lies outside noBackupFilesDir is named in the rules for Android's backup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRulesTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** The excluded files, by the element they stand in. */
    private fun excluded(rules: Int): Map<String, Set<File>> {
        val xml = app.resources.getXml(rules)
        val out = mutableMapOf<String, Set<File>>()
        var around = ""
        while (xml.next() != XmlPullParser.END_DOCUMENT) if (xml.eventType == XmlPullParser.START_TAG) {
            if (xml.name != "exclude") { around = xml.name; continue }
            val base = when (val d = xml.getAttributeValue(null, "domain")) {
                "file" -> app.filesDir
                "sharedpref" -> File(app.dataDir, "shared_prefs")
                else -> error(d)
            }
            out[around] = out[around].orEmpty() + File(base, xml.getAttributeValue(null, "path"))
        }
        return out
    }

    @Test
    fun sideTwoThatWaitsIsLeftOutAndSoIsItsName() {
        val file = File(ManualDuplex.newDir(app, 1), "side2.pwg").apply { writeText("pages") }
        ManualDuplex.keep(app, PendingBacks(1, "Will", "k", "Office", "http://localhost", "ipp://localhost", "application/pdf", listOf(file.path), JobOptions(), 1, 2, FlipEdge.LONG, false))
        val name = File(app.dataDir, "shared_prefs").listFiles()!!.single { "Will" in it.readText() }
        val old = excluded(R.xml.backup_content)
        val new = excluded(R.xml.data_extraction_rules)
        assertEquals(setOf("full-backup-content"), old.keys)
        assertEquals(setOf("cloud-backup", "device-transfer"), new.keys)
        for (rules in old.values + new.values) {
            assertEquals("and nothing else", setOf(file.parentFile!!.parentFile, name), rules)
        }
        ManualDuplex.clear(app)
    }

    @Test
    fun myFilesAndPinsAreWhereAndroidMakesNoBackup() {
        assertTrue(Library.of(app).dir.startsWith(app.noBackupFilesDir))
        assertTrue(Locks.of(app).file.startsWith(app.noBackupFilesDir))
    }
}
