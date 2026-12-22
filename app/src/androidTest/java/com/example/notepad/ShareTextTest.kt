package com.example.notepad

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.EditText
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.typeText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.Note
import com.example.notepad.security.SecurityPrefs
import com.example.notepad.ui.LockActivity
import com.example.notepad.ui.NoteEditorActivity
import com.example.notepad.ui.ShareReceiverActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Text shared from another app, sent the way another app would: to the exported activity. */
@RunWith(AndroidJUnit4::class)
class ShareTextTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @Before
    fun resetState() = TestPrereqs.resetAppState()

    @After
    fun tearDown() {
        instrumentation.runOnMainSync { liveActivities().forEach { it.finish() } }
        instrumentation.waitForIdleSync()
        TestPrereqs.resetAppState()
    }

    private fun liveActivities(): List<Activity> {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        return listOf(Stage.CREATED, Stage.STARTED, Stage.RESUMED, Stage.PAUSED, Stage.STOPPED)
            .flatMap { monitor.getActivitiesInStage(it) }.distinct()
    }

    private fun waitForScreen(expected: Class<out Activity>): Activity {
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            var found: Activity? = null
            instrumentation.runOnMainSync {
                found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
            }
            found?.takeIf { expected.isInstance(it) }?.let { return it }
            instrumentation.waitForIdleSync()
        }
        throw AssertionError("${expected.simpleName} never came up")
    }

    private fun share(subject: String?, text: String?, extras: Intent.() -> Unit = {}) = context.startActivity(
        Intent(Intent.ACTION_SEND).setClass(context, ShareReceiverActivity::class.java).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply(extras)
    )

    private fun savedNotes(): List<Note> = runBlocking { AppDatabase.getInstance(context).noteDao().getAllForExport() }

    private fun leave(activity: Activity): List<Note> {
        instrumentation.runOnMainSync { activity.finish() }
        val deadline = System.currentTimeMillis() + 5000
        while (savedNotes().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        return savedNotes()
    }

    @Test
    fun sharedText_opensAsANewPlainNote_ignoringOtherExtras() {
        val existing = runBlocking {
            AppDatabase.getInstance(context).noteDao().insert(Note(title = "Existing", body = "mine"))
        }
        share("A page", "<b>not bold</b>") {
            putExtra(NoteEditorActivity.EXTRA_NOTE_ID, existing)
            putExtra(NoteEditorActivity.EXTRA_NOTE_TYPE, Note.TYPE_CHECKLIST)
        }
        val editor = waitForScreen(NoteEditorActivity::class.java)
        onView(withId(R.id.titleInput)).check(matches(withText("A page")))
        onView(withId(R.id.bodyInput)).check(matches(withText("<b>not bold</b>")))

        instrumentation.runOnMainSync { editor.finish() }
        val deadline = System.currentTimeMillis() + 5000
        while (savedNotes().size < 2 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        val new = savedNotes().single { it.id != existing }
        assertEquals("<b>not bold</b>", new.body)
        assertFalse(new.isFormatted)
        assertEquals(Note.TYPE_TEXT, new.type)
        assertEquals("mine", savedNotes().single { it.id == existing }.body)
    }

    @Test
    fun whileLocked_thePinComesFirst_andTheTextIsStillThere() {
        SecurityPrefs.setPin(context, "1234")
        com.example.notepad.security.LockState.clockForTesting = { Long.MAX_VALUE / 2 }
        try {
            share("Subject", "kept")
            waitForScreen(LockActivity::class.java)
            assertTrue(savedNotes().isEmpty())
            onView(withId(R.id.pinInput)).perform(typeText("1234"), closeSoftKeyboard())
            onView(withId(R.id.unlockButton)).perform(click())

            val editor = waitForScreen(NoteEditorActivity::class.java)
            onView(withId(R.id.bodyInput)).check(matches(withText("kept")))
            assertEquals("Subject", leave(editor).single().title)
        } finally {
            com.example.notepad.security.LockState.clockForTesting = null
        }
    }

    @Test
    fun recreatedEditor_doesNotPutTheOriginalTextBack() {
        share("Subject", "original")
        val editor = waitForScreen(NoteEditorActivity::class.java)
        instrumentation.runOnMainSync {
            editor.findViewById<EditText>(R.id.bodyInput).setText("changed")
            editor.recreate()
        }
        instrumentation.waitForIdleSync()
        val recreated = waitForScreen(NoteEditorActivity::class.java)
        onView(withId(R.id.bodyInput)).check(matches(withText("changed")))
        assertEquals("changed", leave(recreated).single().body)
    }

    @Test
    fun nothingToShare_opensNoEditor_andSavesNothing() {
        share(null, "  \n ")
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync { assertTrue(liveActivities().none { it is NoteEditorActivity }) }
        assertTrue(savedNotes().isEmpty())
    }
}
