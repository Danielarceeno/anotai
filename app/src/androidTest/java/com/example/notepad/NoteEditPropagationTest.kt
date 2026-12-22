package com.example.notepad

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.DayMath
import com.example.notepad.data.FolderRepository
import com.example.notepad.data.Note
import com.example.notepad.data.NoteRepository
import com.example.notepad.ui.CalendarActivity
import com.example.notepad.ui.MainActivity
import com.example.notepad.ui.NoteEditorActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Edits made outside the note editor (pin, calendar checkboxes, folder changes) used to keep the
 * old modifiedDate, so the Drive merge -- newer modifiedDate wins -- never carried them to
 * another device. See NoteEditsTest for the merge side of this.
 */
@RunWith(AndroidJUnit4::class)
class NoteEditPropagationTest {

    @get:Rule
    val permissionRule = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        GrantPermissionRule.grant()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var repository: NoteRepository
    private lateinit var folderRepository: FolderRepository

    @Before
    fun setUp() {
        TestPrereqs.resetAppState()
        val db = AppDatabase.getInstance(context)
        repository = NoteRepository(db.noteDao(), context, db.noteTombstoneDao())
        folderRepository = FolderRepository(db.folderDao(), db.noteDao())
    }

    private fun insert(note: Note): Long = runBlocking { repository.insert(note) }
    private fun load(id: Long): Note = runBlocking { repository.getById(id)!! }

    private fun pollUntil(id: Long, timeoutMs: Long = 5000, condition: (Note) -> Boolean): Note {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !condition(load(id))) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
        return load(id)
    }

    @Test
    fun pinningFromTheNotesList_bumpsModifiedDate() {
        val id = insert(Note(title = "Pin me", body = "", modifiedDate = 100L))

        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.pinButton)).perform(click())
            val pinned = pollUntil(id) { it.pinned }

            assertTrue(pinned.pinned)
            assertTrue("the pin must look newer than other devices' copies", pinned.modifiedDate > 100L)
        }
    }

    @Test
    fun markingDoneFromTheCalendar_bumpsModifiedDate() {
        val id = insert(Note(title = "Do me", body = "", dueDate = DayMath.startOfToday(), modifiedDate = 100L))
        val intent = Intent(context, CalendarActivity::class.java).putExtra(CalendarActivity.EXTRA_OPEN_TODAY, true)

        ActivityScenario.launch<CalendarActivity>(intent).use {
            onView(withContentDescription(R.string.mark_done)).perform(click())
            val done = pollUntil(id) { it.completed }

            assertTrue(done.completed)
            assertTrue(done.modifiedDate > 100L)
        }
    }

    @Test
    fun tickingAChecklistItemFromTheCalendar_bumpsModifiedDate() {
        val id = insert(
            Note(
                title = "Groceries", body = "[ ] Milk", type = Note.TYPE_CHECKLIST,
                dueDate = DayMath.startOfToday(), modifiedDate = 100L
            )
        )
        val intent = Intent(context, CalendarActivity::class.java).putExtra(CalendarActivity.EXTRA_OPEN_TODAY, true)

        ActivityScenario.launch<CalendarActivity>(intent).use {
            onView(withText("Milk")).perform(click())
            val ticked = pollUntil(id) { it.body == "[x] Milk" }

            assertEquals("[x] Milk", ticked.body)
            assertTrue(ticked.modifiedDate > 100L)
        }
    }

    /** Used to be dated with this device's clock alone, so the older copy in Drive won the next
     *  sync and the edit was lost. */
    @Test
    fun editingInTheEditor_aNoteFromADeviceWhoseClockIsAhead_staysNewer() {
        val future = System.currentTimeMillis() + 3_600_000L
        val id = insert(Note(title = "Ahead", body = "", modifiedDate = future))
        val intent = Intent(context, NoteEditorActivity::class.java).putExtra(NoteEditorActivity.EXTRA_NOTE_ID, id)

        ActivityScenario.launch<NoteEditorActivity>(intent).use {
            onView(withText("Ahead")).perform(replaceText("Edited"))
        }
        val edited = pollUntil(id) { it.title == "Edited" }

        assertEquals("Edited", edited.title)
        assertTrue(edited.modifiedDate > future)
    }

    @Test
    fun edit_leavesAnUnchangedNoteAlone() {
        val id = insert(Note(title = "Same", body = "", modifiedDate = 100L))

        runBlocking { repository.edit(id) { it.copy(pinned = false) } }

        assertEquals(100L, load(id).modifiedDate)
    }

    @Test
    fun deletingAFolder_bumpsItsActiveNotesOnly() {
        val folderId = runBlocking { folderRepository.insert("Work") }
        val filed = insert(Note(title = "Filed", body = "", folderId = folderId, modifiedDate = 100L))
        val future = System.currentTimeMillis() + 3_600_000L
        val fromTheFuture = insert(Note(title = "Ahead", body = "", folderId = folderId, modifiedDate = future))
        val unrelated = insert(Note(title = "Elsewhere", body = "", modifiedDate = 100L))
        val trashed = insert(
            Note(title = "Trashed", body = "", folderId = folderId, modifiedDate = 100L, activeState = Note.TRASHED)
        )

        runBlocking { folderRepository.delete(folderRepository.getAll().single()) }

        assertEquals(0L, load(filed).folderId)
        assertTrue(load(filed).modifiedDate > 100L)
        assertEquals(future + 1, load(fromTheFuture).modifiedDate)
        assertEquals(100L, load(unrelated).modifiedDate)
        assertEquals(0L, load(trashed).folderId)
        assertEquals(100L, load(trashed).modifiedDate)
    }
}
