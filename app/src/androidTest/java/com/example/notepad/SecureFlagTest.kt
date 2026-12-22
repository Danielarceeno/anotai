package com.example.notepad

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.Note
import com.example.notepad.security.SecurityPrefs
import com.example.notepad.ui.CalendarActivity
import com.example.notepad.ui.MainActivity
import com.example.notepad.ui.NoteEditorActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Screenshots and the recent-apps preview are blocked only when the user asked for protection:
 *  the app PIN is on, or the note open in the editor has its own password. */
@RunWith(AndroidJUnit4::class)
class SecureFlagTest {

    /** Otherwise the calendar's own permission request covers it and it never resumes. */
    @get:Rule
    val permissionRule = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        GrantPermissionRule.grant()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun resetState() {
        TestPrereqs.resetAppState()
    }

    @After
    fun clearPin() {
        SecurityPrefs.clearPin(context)
    }

    private fun <A : Activity> ActivityScenario<A>.isSecure(): Boolean {
        var secure = false
        onActivity { secure = it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }
        return secure
    }

    private fun <A : Activity> ActivityScenario<A>.pauseAndResume() {
        moveToState(Lifecycle.State.STARTED)
        moveToState(Lifecycle.State.RESUMED)
    }

    private fun <A : Activity> assertFollowsThePin(scenario: ActivityScenario<A>) = scenario.use {
        assertFalse("no PIN: screenshots stay allowed", it.isSecure())
        SecurityPrefs.setPin(context, "1234")
        it.pauseAndResume()
        assertTrue("PIN just turned on", it.isSecure())
        SecurityPrefs.clearPin(context)
        it.pauseAndResume()
        assertFalse("PIN just turned off", it.isSecure())
    }

    @Test
    fun notesList_followsThePinSetting() = assertFollowsThePin(ActivityScenario.launch(MainActivity::class.java))

    /** Not a LockGuardedActivity, so it needs its own check. */
    @Test
    fun calendar_followsThePinSetting() = assertFollowsThePin(ActivityScenario.launch(CalendarActivity::class.java))

    @Test
    fun editor_isSecureForANoteWithAPassword_evenWithoutAPin() {
        openNote(Note(title = "Protected", body = "secret", passwordHash = "ab", passwordSalt = "cd")).use {
            // The note loads in the background after launch.
            val deadline = System.currentTimeMillis() + 5000
            while (!it.isSecure() && System.currentTimeMillis() < deadline) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            }
            assertTrue(it.isSecure())
        }
    }

    @Test
    fun editor_isNotSecureForAnOrdinaryNote() {
        openNote(Note(title = "Ordinary", body = "body")).use {
            androidx.test.espresso.Espresso.onIdle()
            assertFalse(it.isSecure())
        }
    }

    private fun openNote(note: Note): ActivityScenario<NoteEditorActivity> {
        val id = runBlocking { AppDatabase.getInstance(context).noteDao().insert(note) }
        return ActivityScenario.launch(
            Intent(context, NoteEditorActivity::class.java).putExtra(NoteEditorActivity.EXTRA_NOTE_ID, id)
        )
    }
}
