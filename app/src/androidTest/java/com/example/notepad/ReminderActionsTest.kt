package com.example.notepad

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.DayMath
import com.example.notepad.data.Note
import com.example.notepad.data.RecurrenceUtils
import com.example.notepad.data.RemindersCache
import com.example.notepad.notification.ReminderCheckResult
import com.example.notepad.notification.ReminderNotifier
import com.example.notepad.notification.SnoozeReceiver
import com.example.notepad.ui.CalendarActivity
import com.example.notepad.ui.NoteEditorActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The reminder notification's own buttons, pressed by sending the posted notification's real
 *  PendingIntents. The calendar stays open: some phones freeze a process with nothing on screen. */
@RunWith(AndroidJUnit4::class)
class ReminderActionsTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dao get() = AppDatabase.getInstance(context).noteDao()
    private val today = DayMath.startOfToday()

    @get:Rule
    val permissionRule = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        GrantPermissionRule.grant()
    }

    @Before
    fun resetState() = TestPrereqs.resetAppState()

    @After
    fun tearDown() = TestPrereqs.resetAppState()

    private fun insert(note: Note): Long = runBlocking { dao.insert(note) }.also { RemindersCache.invalidate() }
    private fun stored(id: Long): Note = runBlocking { dao.getById(id)!! }

    private fun posted(): Notification? = NotificationManagerCompat.from(context).activeNotifications
        .firstOrNull { it.id == ReminderNotifier.NOTIFICATION_ID }?.notification

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5000
        while (!condition()) {
            assertTrue("timed out waiting for: $what", System.currentTimeMillis() < deadline)
            Thread.sleep(50)
        }
    }

    private fun withCalendarOpen(block: () -> Unit) {
        val intent = Intent(context, CalendarActivity::class.java).putExtra(CalendarActivity.EXTRA_OPEN_TODAY, true)
        ActivityScenario.launch<CalendarActivity>(intent).use {
            waitUntil("the notification") { posted() != null }
            block()
        }
    }

    private fun doneButton() = posted()!!.actions[0]

    @Test
    fun done_completesOnlyTheNamedNote_thenOffersTheNext_andTheOpenPanelFollows() {
        val first = insert(Note(title = "First", body = "", dueDate = today, repetition = Note.REPEAT_DAILY))
        val second = insert(Note(title = "Second", body = "", dueDate = today))
        withCalendarOpen {
            val button = doneButton()
            assertEquals(context.getString(R.string.notification_done_first, "First"), button.title.toString())
            button.actionIntent.send()
            waitUntil("only the second note left") {
                posted()?.actions?.get(0)?.title?.toString() == context.getString(R.string.notification_done)
            }

            assertTrue(RecurrenceUtils.isCompletedOn(stored(first), today))
            assertFalse(RecurrenceUtils.isCompletedOn(stored(first), DayMath.addDays(today, 1)))
            assertFalse(stored(second).completed)
            onView(withId(R.id.daySummary))
                .check(matches(withText(context.resources.getQuantityString(R.plurals.day_summary, 2, 1, 2))))

            // The button that was on screen before still belongs to the first note.
            button.actionIntent.send()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertFalse(stored(second).completed)
        }
    }

    @Test
    fun done_onTheLastNote_removesTheNotification() {
        val id = insert(Note(title = "Only", body = "", dueDate = today))
        withCalendarOpen {
            doneButton().actionIntent.send()
            waitUntil("the notification to go") { posted() == null }
            assertTrue(stored(id).completed)
        }
    }

    @Test
    fun buttons_neverShowTheTextOfAProtectedNote() {
        insert(Note(title = "", body = "secret text", dueDate = today, passwordHash = "h", passwordSalt = "00"))
        insert(Note(title = "Other", body = "", dueDate = today))
        withCalendarOpen {
            posted()!!.actions.forEach { assertFalse(it.title.contains("secret")) }
        }
    }

    @Test
    fun snooze_survivesOpeningTheApp() {
        insert(Note(title = "Later", body = "", dueDate = today))
        withCalendarOpen {
            SnoozeReceiver.snoozeActionPendingIntent(context).send()
            waitUntil("the notification to go") { posted() == null }
        }
        // What opening the app runs, called directly to know that it has finished.
        assertEquals(ReminderCheckResult.SNOOZED, runBlocking { ReminderNotifier.checkAndNotify(context) })
        assertEquals(null, posted())
    }

    @Test
    fun savingAnEditorOpenedBeforehand_keepsTheNoteDone() {
        val id = insert(Note(title = "Edited", body = "", dueDate = today))
        val intent = Intent(context, NoteEditorActivity::class.java).putExtra(NoteEditorActivity.EXTRA_NOTE_ID, id)
        ActivityScenario.launch<NoteEditorActivity>(intent).use { scenario ->
            onView(withId(R.id.titleInput)).check(matches(withText("Edited")))
            runBlocking { ReminderNotifier.checkAndNotify(context) }
            waitUntil("the notification") { posted() != null }
            doneButton().actionIntent.send()
            waitUntil("done") { stored(id).completed }
            scenario.onActivity { it.findViewById<android.widget.EditText>(R.id.titleInput).append(" again") }
        }
        waitUntil("the edit to be saved") { stored(id).title == "Edited again" }
        assertTrue(stored(id).completed)
    }
}
