package app.printjet.remind

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.files.Reminder
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** Alarms and notifications of reminders, whatever happens to their documents. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemindersTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val now = System.currentTimeMillis()

    private val times get() = shadowOf(alarms).scheduledAlarms.map { it.triggerAtMs }.sorted()

    private suspend fun doc(reminder: Reminder?, folder: String? = null): Doc =
        library.add(File(app.filesDir, "Lease.txt").apply { writeText("x") }, folder = folder) { it.copy(reminder = reminder) }

    private suspend fun set(doc: Doc, reminder: Reminder?) = library.update(doc.id) { it.copy(reminder = reminder) }

    /** Android's broadcast for the alarm at [at]; waits for the thread that handles it. */
    private fun ring(at: Long) {
        val alarm = shadowOf(alarms).scheduledAlarms.single { it.triggerAtMs == at }
        Reminders.ring(app, shadowOf(alarm.operation).savedIntent.data!!)
    }

    private fun shown() = notifications.activeNotifications.toList()
    private fun Notification.text(key: String) = extras.getCharSequence(key).toString()

    @Test
    fun theAlarmIsExactWakesThePhoneAndRingsWhenIdle() = runBlocking {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        doc(Reminder(now + hour, "Pay", now + 2 * hour))
        assertEquals(listOf(now + hour, now + 2 * hour), times)
        val alarm = shadowOf(alarms).scheduledAlarms.first()
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
        assertTrue(alarm.isAllowWhileIdle)
        assertEquals("exact", 0L, alarm.windowLengthMs)
    }

    @Test
    fun editingReplacesTheEarlierAlarms() = runBlocking {
        val doc = doc(Reminder(now + hour, "", now + 2 * hour))
        set(doc, Reminder(now + 3 * hour))
        assertEquals(listOf(now + 3 * hour), times)
        set(doc, null)
        assertEquals(emptyList<Long>(), times)
    }

    @Test
    fun aReminderGoesWithItsDocumentAndComesBackWithIt() = runBlocking {
        val folder = library.addFolder("Flat")
        val doc = doc(Reminder(now + hour), folder.id)
        library.bin(listOf(folder.id))
        assertEquals("in a binned folder", emptyList<Long>(), times)
        library.restore(listOf(folder.id))
        assertEquals(listOf(now + hour), times)
        library.copy(listOf(doc.id), null)
        assertEquals("a copy has none", listOf(now + hour), times)
        library.delete(listOf(doc.id))
        assertEquals(emptyList<Long>(), times)
    }

    @Test
    fun aRestartSetsWhatIsStillToComeAndSkipsTheRest() = runBlocking {
        doc(Reminder(now - hour, "", now + hour))
        shadowOf(alarms).scheduledAlarms.forEach { alarms.cancel(it.operation!!) }
        assertEquals(emptyList<Long>(), times)
        val receiver = app.packageManager.queryBroadcastReceivers(Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(app.packageName), 0)
        assertTrue(receiver.any { it.activityInfo.name == ReminderReceiver::class.java.name })
        for (action in listOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED, AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED))
            assertTrue(action, app.packageManager.queryBroadcastReceivers(Intent(action).setPackage(app.packageName), 0).any { it.activityInfo.name == ReminderReceiver::class.java.name })
        ReminderReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        val end = System.currentTimeMillis() + 10_000
        while (times.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(20)
        assertEquals(listOf(now + hour), times)
        assertEquals("nothing late", 0, shown().size)
    }

    @Test
    fun theNotificationNamesTheDocumentAndOpensIt() = runBlocking {
        val doc = doc(Reminder(now + hour, "Give notice"))
        ring(now + hour)
        val n = shown().single().notification
        assertEquals("Lease", n.text(Notification.EXTRA_TITLE))
        assertEquals("Give notice", n.text(Notification.EXTRA_TEXT))
        assertEquals(NotificationManager.IMPORTANCE_HIGH, notifications.getNotificationChannel(n.channelId).importance)
        assertEquals("Reminders", notifications.getNotificationChannel(n.channelId).name)
        assertTrue("goes when tapped", n.flags and Notification.FLAG_AUTO_CANCEL != 0)
        val intent = shadowOf(n.contentIntent).savedIntent
        val model = AppModel(app)
        assertTrue(model.openIntent(intent))
        assertEquals(doc.id, model.openDoc.value)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun withoutWordsItHasASentenceOfItsOwn() = runBlocking {
        doc(Reminder(now + hour))
        ring(now + hour)
        assertEquals("It's time to look at this document.", shown().single().notification.text(Notification.EXTRA_TEXT))
    }

    @Test
    fun aLockedDocumentIsNotNamed() = runBlocking {
        val locked = doc(Reminder(now + hour, "Call"))
        library.update(locked.id) { it.copy(lock = ItemLock("1", false)) }
        val folder = library.addFolder("Private") { it.copy(lock = ItemLock("1", false)) }
        doc(Reminder(now + 2 * hour, "Call"), folder.id)
        doc(Reminder(now + 3 * hour), Library.SAFE)
        for (i in 1..3) ring(now + i * hour)
        assertEquals(3, shown().size)
        for (n in shown().map { it.notification }) {
            assertFalse(n.toString() + n.extras, "Lease" in n.text(Notification.EXTRA_TITLE) + n.text(Notification.EXTRA_TEXT))
            assertEquals("PrintJet", n.text(Notification.EXTRA_TITLE))
            assertFalse("no words either: a phone may show all of it when it is locked", "Call" in n.extras.keySet().map { n.extras.get(it).toString() }.joinToString())
        }
    }

    @Test
    fun aNotificationThatShowsLosesTheNameWithThePin() = runBlocking {
        val folder = library.addFolder("Private")
        doc(Reminder(now + hour, "Call"), folder.id)
        val waiting = doc(Reminder(now + 2 * hour, "Call"))
        ring(now + hour)
        assertEquals("Lease", shown().single().notification.text(Notification.EXTRA_TITLE))
        library.update(folder.id) { it.copy(lock = ItemLock("1", false)) }
        assertEquals("PrintJet", shown().single().notification.text(Notification.EXTRA_TITLE))
        assertFalse("Call" in shown().single().notification.text(Notification.EXTRA_TEXT))
        library.update(waiting.id) { it.copy(lock = ItemLock("1", false)) }
        assertEquals("one that didn't ring yet doesn't show now", 1, shown().size)
    }

    @Test
    fun allWordsShowWhenItIsOpenedOut() = runBlocking {
        val words = "Send the signed copy to the landlord before the end of March"
        doc(Reminder(now + hour, words))
        ring(now + hour)
        assertEquals(words, shown().single().notification.text(Notification.EXTRA_BIG_TEXT))
    }

    @Test
    fun aFullPhoneStillOpensTheDocument() = runBlocking {
        val doc = doc(Reminder(now - hour))
        // The list of files can't be written.
        File(library.dir, "index.json.part").mkdirs()
        Reminders.clearPassed(app, doc.id)
        assertEquals(Reminder(now - hour), library.tree[doc.id]!!.reminder)
    }

    @Test
    fun anAlarmThatIsNoLongerWantedShowsNothing() = runBlocking {
        val doc = doc(Reminder(now + hour))
        val old = shadowOf(shadowOf(alarms).scheduledAlarms.single().operation).savedIntent.data!!
        set(doc, Reminder(now + 2 * hour))
        Reminders.ring(app, old)
        library.bin(listOf(doc.id))
        Reminders.ring(app, old)
        library.delete(listOf(doc.id))
        Reminders.ring(app, old)
        assertEquals(0, shown().size)
    }

    @Test
    fun deletingTheReminderTakesItsNotificationAway() = runBlocking {
        val doc = doc(Reminder(now + hour, "", now + 2 * hour))
        ring(now + hour)
        assertEquals(1, shown().size)
        set(doc, null)
        assertEquals(0, shown().size)
    }

    @Test
    fun openingADocumentForgetsWhatHasPassed() = runBlocking {
        val both = doc(Reminder(now - 2 * hour, "x", now - hour))
        val one = doc(Reminder(now - hour, "y", now + hour))
        Reminders.clearPassed(app, both.id)
        Reminders.clearPassed(app, one.id)
        assertNull(library.tree[both.id]!!.reminder)
        assertEquals(Reminder(now + hour, "y"), library.tree[one.id]!!.reminder)
        assertEquals(listOf(now + hour), times)
    }
}
