package com.example.notepad

import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.pressImeActionButton
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.Note
import com.example.notepad.ui.NoteEditorActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Text typed in a checklist's "add item" row but never submitted with the keyboard action used to
 * be dropped on leaving the editor. It must be saved exactly once, however often the screen is
 * paused. Uses `replaceText`, not `typeText`: the keyboard's own timing (see `TESTING.md`'s
 * "Flaky tests") isn't what's under test.
 */
@RunWith(AndroidJUnit4::class)
class ChecklistPendingItemTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun resetState() {
        TestPrereqs.resetAppState()
    }

    private fun launchNewChecklist(): ActivityScenario<NoteEditorActivity> = ActivityScenario.launch(
        Intent(context, NoteEditorActivity::class.java)
            .putExtra(NoteEditorActivity.EXTRA_NOTE_TYPE, Note.TYPE_CHECKLIST)
    )

    private fun savedNotes() = runBlocking { AppDatabase.getInstance(context).noteDao().getAllForExport() }

    /** Saving runs on applicationScope, which Espresso doesn't wait for. */
    private fun assertOnlySavedBody(expected: String) {
        val deadline = System.currentTimeMillis() + 5000
        while (savedNotes().map { it.body } != listOf(expected) && System.currentTimeMillis() < deadline) {
            runBlocking { delay(50) }
        }
        assertEquals(listOf(expected), savedNotes().map { it.body })
    }

    @Test
    fun onlyPendingText_inANewChecklist_isSaved() {
        launchNewChecklist().use {
            onView(withId(R.id.newItemText)).perform(replaceText("Milk"))
            closeSoftKeyboard()
        }
        assertOnlySavedBody("[ ] Milk")
    }

    @Test
    fun blankPendingText_savesNothing() {
        launchNewChecklist().use {
            onView(withId(R.id.newItemText)).perform(replaceText("   "))
            closeSoftKeyboard()
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertEquals(emptyList<Note>(), savedNotes())
    }

    @Test
    fun pausingResumingThenSubmitting_keepsASingleItem() {
        launchNewChecklist().use { scenario ->
            onView(withId(R.id.newItemText)).perform(replaceText("Milk"))
            closeSoftKeyboard()

            scenario.moveToState(Lifecycle.State.STARTED)
            assertOnlySavedBody("[ ] Milk")
            scenario.moveToState(Lifecycle.State.RESUMED)
            onView(withId(R.id.newItemText)).check(matches(withText("Milk")))

            onView(withId(R.id.newItemText)).perform(pressImeActionButton())
            // Submitting has to empty the row, or its text would be saved again as "pending".
            onView(withId(R.id.newItemText)).check(matches(withText("")))
            onView(withId(R.id.newItemText)).perform(replaceText("Eggs"))
            closeSoftKeyboard()
        }
        assertOnlySavedBody("[ ] Milk\n[ ] Eggs")
    }

    @Test
    fun rotating_neitherLosesNorDuplicatesIt() {
        launchNewChecklist().use { scenario ->
            onView(withId(R.id.newItemText)).perform(replaceText("Milk"))
            closeSoftKeyboard()
            // Saved before recreating: recreate() racing the very first insert is a separate,
            // older limitation (see NoteEditorActivity.pendingNewNoteUuid).
            scenario.moveToState(Lifecycle.State.STARTED)
            assertOnlySavedBody("[ ] Milk")
            scenario.moveToState(Lifecycle.State.RESUMED)

            scenario.recreate()
        }
        assertOnlySavedBody("[ ] Milk")
    }
}
