package com.example.notepad

import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.typeText
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.Note
import com.example.notepad.ui.NoteEditorActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression guard for the historical duplicate/lost-note bug `TESTING.md`'s "Known gaps"
 * section flags as untested: `saveIfNeeded()`'s background save runs on
 * [com.example.notepad.NotepadApplication.applicationScope], deliberately *not* this Activity's
 * own `lifecycleScope`, specifically so the Activity being destroyed mid-save (back press, home
 * button, app switch) can't cancel the write. This forces exactly that race with a testability
 * seam ([NoteEditorActivity.saveRaceHookForTesting]) and proves the note lands exactly once --
 * confirmed as a real regression test: temporarily switching that `applicationScope.launch` to
 * `lifecycleScope.launch` makes this test fail (0 notes saved instead of 1), then restoring it
 * makes it pass again (see the commit message for that before/after).
 */
@RunWith(AndroidJUnit4::class)
class NoteEditorSaveRaceTest {

    @Before
    fun resetState() {
        TestPrereqs.resetAppState()
    }

    @After
    fun clearHook() {
        NoteEditorActivity.saveRaceHookForTesting = null
    }

    @Test
    fun savingSurvives_activityDestroyedWhileTheWriteIsStillInFlight() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dao = AppDatabase.getInstance(context).noteDao()
        val title = "Race test note ${System.nanoTime()}"

        val reachedHook = CompletableDeferred<Unit>()
        val releaseHook = CompletableDeferred<Unit>()
        NoteEditorActivity.saveRaceHookForTesting = {
            reachedHook.complete(Unit)
            releaseHook.await()
        }

        val intent = Intent(context, NoteEditorActivity::class.java).apply {
            putExtra(NoteEditorActivity.EXTRA_NOTE_TYPE, Note.TYPE_TEXT)
        }
        val scenario = ActivityScenario.launch<NoteEditorActivity>(intent)
        try {
            onView(withId(R.id.titleInput)).perform(typeText(title), closeSoftKeyboard())
            // NoteEditorActivity.onPause() always calls saveIfNeeded(), finishing or not -- no
            // need to actually finish()/press back (which, with no other Activity in this test's
            // task, throws Espresso's own NoActivityResumedException and tears down the whole
            // app process, taking later tests in the same instrumentation run down with it).
            // Moving the ActivityScenario's own lifecycle state down triggers onPause() the same
            // way, entirely through ActivityScenario's API instead of a real back-stack change.
            scenario.moveToState(Lifecycle.State.CREATED)

            runBlocking { withTimeout(5000) { reachedHook.await() } }

            // The coroutine is now parked mid-save, on applicationScope. Force the Activity all
            // the way through onStop/onDestroy while it's still parked there -- if the save were
            // on lifecycleScope instead, this would cancel it.
            scenario.moveToState(Lifecycle.State.DESTROYED)

            releaseHook.complete(Unit)

            val deadline = System.currentTimeMillis() + 10000
            var matches: List<Note> = emptyList()
            while (System.currentTimeMillis() < deadline) {
                matches = runBlocking { dao.getAllForExport() }.filter { it.title == title }
                if (matches.isNotEmpty()) break
                runBlocking { kotlinx.coroutines.delay(100) }
            }
            org.junit.Assert.assertEquals(
                "The note must be saved exactly once despite the Activity being destroyed mid-save",
                1, matches.size
            )
        } finally {
            // Already DESTROYED above; close() on top of that is a documented no-op, not a double-destroy.
            scenario.close()
        }
    }

    /**
     * The other end of the race: rotating while the first save of a new note hasn't finished, and
     * after it has. Both used to leave two rows. When the save finished before the state was kept,
     * its uuid had just been cleared, so the new instance thought it was a new note; and leaving
     * the new instance before it had read the row back inserted what the restored views showed.
     */
    @Test
    fun recreatingWhileTheFirstSaveIsInFlight_keepsOneRow() = recreateDuringFirstSave { scenario, release ->
        scenario.recreate()
        release()
    }

    @Test
    fun recreatingAfterTheFirstSaveFinished_keepsOneRow() = recreateDuringFirstSave { scenario, release ->
        release()
        // Paused and saved; its state is only kept, and the instance replaced, below.
        awaitRows(1)
        scenario.recreate()
    }

    private val title = "Rotation race ${System.nanoTime()}"

    private fun rows(): List<Note> {
        val dao = AppDatabase.getInstance(InstrumentationRegistry.getInstrumentation().targetContext).noteDao()
        return runBlocking { dao.getAllForExport() }.filter { it.title == title }
    }

    private fun awaitRows(count: Int) = runBlocking {
        withTimeout(10_000) { while (rows().size < count) kotlinx.coroutines.delay(50) }
    }

    private fun recreateDuringFirstSave(recreate: (ActivityScenario<NoteEditorActivity>, () -> Unit) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val reachedHook = CompletableDeferred<Unit>()
        val releaseHook = CompletableDeferred<Unit>()
        NoteEditorActivity.saveRaceHookForTesting = {
            reachedHook.complete(Unit)
            releaseHook.await()
        }
        val intent = Intent(context, NoteEditorActivity::class.java)
            .putExtra(NoteEditorActivity.EXTRA_NOTE_TYPE, Note.TYPE_CHECKLIST)
        try {
            ActivityScenario.launch<NoteEditorActivity>(intent).use { scenario ->
                onView(withId(R.id.titleInput)).perform(typeText(title), closeSoftKeyboard())
                onView(withId(R.id.newItemText)).perform(typeText("milk"), closeSoftKeyboard())
                scenario.moveToState(Lifecycle.State.STARTED) // onPause, which saves
                runBlocking { withTimeout(5000) { reachedHook.await() } }

                recreate(scenario) { releaseHook.complete(Unit) }
                scenario.recreate() // and once more, right away: likely before the row was read back
            }
            awaitRows(1)
            // Whatever save closing the screen started has the lock or is done; a second row would be
            // there within this time.
            runBlocking { kotlinx.coroutines.delay(1000) }
            val saved = rows()
            org.junit.Assert.assertEquals("one note, however often it was recreated", 1, saved.size)
            org.junit.Assert.assertTrue(saved.single().body, saved.single().body.contains("milk", ignoreCase = true))
        } finally {
            releaseHook.complete(Unit) // the save holds a lock every later editor needs
        }
    }
}
