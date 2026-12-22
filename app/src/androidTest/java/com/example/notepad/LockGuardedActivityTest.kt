package com.example.notepad

import android.app.Activity
import android.content.Intent
import android.widget.EditText
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.example.notepad.data.Note
import com.example.notepad.security.LockState
import com.example.notepad.security.SecurityPrefs
import com.example.notepad.ui.LockActivity
import com.example.notepad.ui.NoteEditorActivity
import com.example.notepad.ui.SearchActivity
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression test for the Fase 6 bug (see `DEV_LOG.md` Session 13): the app's PIN lock was only
 * ever checked in `CalendarActivity.onCreate`/`onResume`. Two concrete holes that left open:
 * 1. [SearchActivity] is `exported="true"` (required so the system search box can reach it) and
 *    had zero PIN check -- any other app on the device could launch it directly and see the full
 *    notes list, a complete bypass of the lock from outside this app entirely.
 * 2. The auto-lock timeout elapsing while sitting in any screen *other* than the calendar never
 *    re-prompted for the PIN on returning to it, since only `CalendarActivity.onResume` checked.
 *
 * `LockGuardedActivity` (the new common base class both of the Activities below now extend)
 * closes both. `SecurityPrefs.setAutoLockMinutes(context, 0)` makes [LockState.isLocked] true
 * deterministically (any elapsed time at all exceeds a 0-minute window) without `Thread.sleep`.
 */
@RunWith(AndroidJUnit4::class)
class LockGuardedActivityTest {

    @Before
    fun setUp() {
        TestPrereqs.resetAppState()
    }

    @After
    fun tearDown() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SecurityPrefs.clearPin(context)
        // Not reset by TestPrereqs.resetAppState() (only the PIN/LockState are) -- left at 0 by
        // either test here, this otherwise leaks into every later test in the same
        // instrumentation run that sets a PIN, making LockState.isLocked() true almost
        // immediately for them too and sending them to the lock screen instead of what they
        // were actually testing.
        SecurityPrefs.setAutoLockMinutes(context, SecurityPrefs.DEFAULT_AUTO_LOCK_MINUTES)
        LockState.clockForTesting = null
    }

    private fun currentlyResumedActivity(): Activity? {
        var found: Activity? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
        }
        return found
    }

    /** `startActivity`/`finish()` called from inside `onResume()` don't preempt that same
     *  `onResume()` call -- the activity that called them still fully reaches RESUMED first, and
     *  the actual transition to the new activity is only processed afterward. A single immediate
     *  check right after `moveToState`/`waitForIdleSync` can race that (the same gap
     *  `SecurityLockFlowTest` already documented for its own, similar check), so this polls
     *  instead -- no `Thread.sleep`, just `waitForIdleSync` in a loop with a timeout. */
    private fun pollUntilResumed(expected: Class<out Activity>, timeoutMs: Long = 5000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (expected.isInstance(currentlyResumedActivity())) return true
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
        return expected.isInstance(currentlyResumedActivity())
    }

    @Test
    fun launchingSearchActivityDirectly_whilePinLocked_opensTheLockScreenInstead() {
        // Simulates the real exploit: an explicit Intent straight at the exported SearchActivity,
        // never going through CalendarActivity's own gate at all -- exactly what another app on
        // the device could do.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SecurityPrefs.setPin(context, "1234")
        SecurityPrefs.setAutoLockMinutes(context, 0)
        assertTrue(LockState.isLocked(context))

        val intent = Intent(context, SearchActivity::class.java).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        ActivityScenario.launch<SearchActivity>(intent).use {
            assertTrue(
                "SearchActivity must redirect to LockActivity instead of showing notes when locked",
                pollUntilResumed(LockActivity::class.java)
            )
        }
    }

    @Test
    fun noteEditorActivity_alreadyOpen_whenTheAutoLockWindowElapses_locksOnTheNextResume() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SecurityPrefs.setPin(context, "1234")
        LockState.markUnlocked() // starts out unlocked, same as having just unlocked normally
        SecurityPrefs.setAutoLockMinutes(context, 5)

        val intent = Intent(context, NoteEditorActivity::class.java).apply {
            putExtra(NoteEditorActivity.EXTRA_NOTE_TYPE, Note.TYPE_TEXT)
        }
        ActivityScenario.launch<NoteEditorActivity>(intent).use { scenario ->
            assertTrue("should open normally while unlocked", currentlyResumedActivity() is NoteEditorActivity)

            // The auto-lock window elapses while this exact screen is still the one on top -- no
            // recreation, just coming back to the same instance via onResume (standing in for the
            // app being backgrounded and returned to, the same onPause/onResume pair a real
            // background/foreground cycle goes through).
            SecurityPrefs.setAutoLockMinutes(context, 0)
            assertTrue(LockState.isLocked(context))
            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.moveToState(Lifecycle.State.RESUMED)

            assertTrue(
                "returning to an already-open note after the auto-lock window elapsed must show the lock screen",
                pollUntilResumed(LockActivity::class.java)
            )
        }
    }

    /** Opens the editor just after unlocking with a 5-minute window, on a clock the test drives.
     *  [advanceMinutes] moves it forward. */
    private fun withUnlockedEditor(block: (ActivityScenario<NoteEditorActivity>, advanceMinutes: (Int) -> Unit) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val now = AtomicLong(1_000L)
        LockState.clockForTesting = { now.get() }
        SecurityPrefs.setPin(context, "1234")
        SecurityPrefs.setAutoLockMinutes(context, 5)
        LockState.markUnlocked()

        val intent = Intent(context, NoteEditorActivity::class.java).apply {
            putExtra(NoteEditorActivity.EXTRA_NOTE_TYPE, Note.TYPE_TEXT)
        }
        ActivityScenario.launch<NoteEditorActivity>(intent).use { scenario ->
            block(scenario) { minutes -> now.addAndGet(minutes * 60_000L) }
        }
    }

    /** Only unlocking used to refresh the auto-lock clock, so the app locked during active use. */
    @Test
    fun touchingTypingAndLeavingAGuardedScreen_eachRestartTheAutoLockWindow() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withUnlockedEditor { scenario, advanceMinutes ->
            advanceMinutes(4)
            onView(withId(R.id.titleInput)).perform(click())
            advanceMinutes(4)
            assertFalse("a touch counts as activity", LockState.isLocked(context))

            // What a soft keyboard does: edits the focused field with no key or touch event.
            scenario.onActivity { it.findViewById<EditText>(R.id.titleInput).append("typed") }
            advanceMinutes(4)
            assertFalse("typing counts as activity", LockState.isLocked(context))

            scenario.moveToState(Lifecycle.State.STARTED)
            advanceMinutes(4)
            assertFalse("the window restarts on leaving the screen", LockState.isLocked(context))
            advanceMinutes(2)
            assertTrue("and still runs out while away", LockState.isLocked(context))
        }
    }

    @Test
    fun activityAfterTheWindowElapsed_doesNotUnlock() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withUnlockedEditor { scenario, advanceMinutes ->
            advanceMinutes(6)
            onView(withId(R.id.titleInput)).perform(click())
            scenario.onActivity { it.findViewById<EditText>(R.id.titleInput).append("typed") }
            scenario.moveToState(Lifecycle.State.STARTED)

            assertTrue(LockState.isLocked(context))
        }
    }
}
