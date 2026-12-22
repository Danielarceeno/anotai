package com.example.notepad

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.Note
import com.example.notepad.ui.ChecklistAdapter
import com.example.notepad.ui.NoteEditorActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NoteEditorDesignTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dao by lazy { AppDatabase.getInstance(context).noteDao() }

    @Before
    fun resetState() = TestPrereqs.resetAppState()

    private fun edit(note: Note, block: (ActivityScenario<NoteEditorActivity>, Long) -> Unit) {
        val id = runBlocking { dao.insert(note) }
        val intent = Intent(context, NoteEditorActivity::class.java).putExtra(NoteEditorActivity.EXTRA_NOTE_ID, id)
        ActivityScenario.launch<NoteEditorActivity>(intent).use { scenario ->
            await(scenario, "note loaded") { it.view<EditText>(R.id.titleInput).text.toString() == note.title }
            block(scenario, id)
        }
    }

    private fun <V : View> NoteEditorActivity.view(id: Int): V = findViewById(id)

    private fun await(scenario: ActivityScenario<NoteEditorActivity>, what: String, condition: (NoteEditorActivity) -> Boolean) {
        val deadline = System.currentTimeMillis() + 5000
        var ok = false
        while (!ok) {
            scenario.onActivity { ok = condition(it) }
            check(ok || System.currentTimeMillis() < deadline) { "timed out waiting for: $what" }
            Thread.sleep(50)
        }
    }

    private fun awaitSaved(id: Long, what: String, condition: (Note) -> Boolean) {
        val deadline = System.currentTimeMillis() + 5000
        while (true) {
            val saved = runBlocking { dao.getById(id) }
            if (saved != null && condition(saved)) return
            check(System.currentTimeMillis() < deadline) { "$what, but was: $saved" }
            Thread.sleep(50)
        }
    }

    /** The list as shown: item texts, "+" for the add row, "#" for the heading. */
    private fun NoteEditorActivity.shownRows(): List<String> {
        val list = view<RecyclerView>(R.id.checklistRecyclerView)
        return (0 until list.adapter!!.itemCount).map { position ->
            val holder = list.findViewHolderForAdapterPosition(position)
            when (holder?.itemViewType) {
                null -> "?"
                ChecklistAdapter.VIEW_TYPE_ADD -> "+"
                ChecklistAdapter.VIEW_TYPE_HEADER -> "#" + (holder.itemView as TextView).text.filter { it.isDigit() }
                else -> holder.itemView.findViewById<EditText>(R.id.itemText).text.toString()
            }
        }
    }

    private fun NoteEditorActivity.tick(position: Int) =
        view<RecyclerView>(R.id.checklistRecyclerView).findViewHolderForAdapterPosition(position)!!
            .itemView.findViewById<CheckBox>(R.id.checkBox).performClick()

    @Test
    fun doneItems_goUnderTheirHeading_butTheSavedOrderStays() {
        val note = Note(title = "List", body = "[ ] A\n[x] B\n[ ] C", type = Note.TYPE_CHECKLIST)
        edit(note) { scenario, id ->
            await(scenario, "B already under the heading") { it.shownRows() == listOf("A", "C", "+", "#1", "B") }
            scenario.onActivity { it.tick(0) }
            await(scenario, "A under the heading too") { it.shownRows() == listOf("C", "+", "#2", "A", "B") }
            scenario.onActivity { it.tick(4) }
            await(scenario, "B back in its place") { it.shownRows() == listOf("B", "C", "+", "#1", "A") }
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            awaitSaved(id, "order must be A, B, C") { it.body == "[x] A\n[ ] B\n[ ] C" }
        }
    }

    @Test
    fun dragging_reordersOpenItemsOnly() {
        val note = Note(title = "List", body = "[ ] A\n[x] B\n[ ] C", type = Note.TYPE_CHECKLIST)
        edit(note) { scenario, id ->
            await(scenario, "list shown") { it.shownRows() == listOf("A", "C", "+", "#1", "B") }
            scenario.onActivity {
                val adapter = it.view<RecyclerView>(R.id.checklistRecyclerView).adapter as ChecklistAdapter
                assertTrue(adapter.canDrag(0))
                for (fixed in 2..4) assertFalse("row $fixed", adapter.canDrag(fixed))
                adapter.moveItem(0, 1)
            }
            await(scenario, "C before A") { it.shownRows() == listOf("C", "A", "+", "#1", "B") }
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            awaitSaved(id, "C before A") { it.body == "[x] B\n[ ] C\n[ ] A" }
        }
    }

    @Test
    fun pinning_isSaved() {
        edit(Note(title = "Text", body = "b")) { scenario, id ->
            scenario.onActivity { it.view<View>(R.id.pinButton).performClick() }
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            awaitSaved(id, "must be pinned") { it.pinned }
        }
    }

    @Test
    fun openingAPinnedNote_leavesItPinnedAndUntouched() {
        edit(Note(title = "Text", body = "b", pinned = true, modifiedDate = 1234L)) { scenario, id ->
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            Thread.sleep(500)
            val saved = runBlocking { dao.getById(id) }!!
            assertTrue(saved.pinned)
            assertEquals(1234L, saved.modifiedDate)
        }
    }

    /** They used to be reachable from text notes only. */
    @Test
    fun aChecklist_alsoOffersReminderFolderAndPhoto() {
        edit(Note(title = "List", body = "[ ] A", type = Note.TYPE_CHECKLIST)) { scenario, _ ->
            scenario.onActivity {
                for (id in intArrayOf(R.id.reminderRow, R.id.folderRow, R.id.photoButton)) assertTrue(it.view<View>(id).isShown)
                assertFalse(it.view<View>(R.id.formatToolbar).isShown)
            }
        }
    }

    @Test
    fun aLockedNote_offersNoneOfItsDetails() {
        edit(Note(title = "Locked", body = "secret", passwordHash = "ab", passwordSalt = "cd", imagePath = "/x.jpg")) { scenario, _ ->
            scenario.onActivity {
                assertTrue(it.view<View>(R.id.lockOverlay).isShown)
                val hidden = intArrayOf(
                    R.id.bodyScroll, R.id.checklistRecyclerView, R.id.reminderRow, R.id.folderRow,
                    R.id.imagePreviewContainer, R.id.photoButton, R.id.passwordButton, R.id.formatToolbar
                )
                for (id in hidden) assertFalse(it.resources.getResourceEntryName(id), it.view<View>(id).isShown)
                assertEquals("", it.view<EditText>(R.id.bodyInput).text.toString())
            }
        }
    }
}
