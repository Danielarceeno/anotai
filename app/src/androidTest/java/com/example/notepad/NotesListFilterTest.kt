package com.example.notepad

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.DayMath
import com.example.notepad.data.Folder
import com.example.notepad.data.Note
import com.example.notepad.data.NoteFilter
import com.example.notepad.data.NoteRepository
import com.example.notepad.ui.MainActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The notes list's filter chips, and what each card says about its note. */
@RunWith(AndroidJUnit4::class)
class NotesListFilterTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db get() = AppDatabase.getInstance(context)
    private val repository get() = NoteRepository(db.noteDao(), context, db.noteTombstoneDao())
    private var workFolder = 0L

    @Before
    fun seed() {
        TestPrereqs.resetAppState()
        runBlocking {
            workFolder = db.folderDao().insert(Folder(name = "Work"))
            db.noteDao().insert(Note(title = "plain", body = "text"))
            db.noteDao().insert(Note(title = "late", body = "", dueDate = DayMath.addDays(DayMath.startOfToday(), -2)))
            db.noteDao().insert(Note(title = "filed", body = "", folderId = workFolder))
            db.noteDao().insert(Note(title = "list", body = "[x] a\n[ ] b", type = Note.TYPE_CHECKLIST))
            db.noteDao().insert(
                Note(title = "secret", body = "[x] hidden", type = Note.TYPE_CHECKLIST, passwordHash = "ab", passwordSalt = "cd")
            )
            db.noteDao().insert(Note(title = "trashed", body = "", type = Note.TYPE_CHECKLIST, activeState = Note.TRASHED))
        }
    }

    @Test
    fun selectAll_reachesOnlyWhatTheFilterShows() = runBlocking {
        suspend fun titles(filter: NoteFilter) =
            repository.getAllIds(filter).map { repository.getById(it)!!.title }.toSet()
        assertEquals(setOf("plain", "late", "filed", "list", "secret"), titles(NoteFilter()))
        assertEquals(setOf("filed"), titles(NoteFilter(workFolder)))
        assertEquals(setOf("list", "secret"), titles(NoteFilter(kind = NoteFilter.Kind.CHECKLISTS)))
        assertEquals(setOf("late"), titles(NoteFilter(kind = NoteFilter.Kind.DATED)))
        assertEquals(emptySet<String>(), titles(NoteFilter(workFolder, NoteFilter.Kind.DATED)))
    }

    @Test
    fun chips_narrowTheList_surviveRotation_andDropTheSelection() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.awaitTitles("plain", "late", "filed", "list", "secret")
            scenario.onActivity { card(it, "plain").performLongClick() }
            scenario.onActivity { chip(it, "Work").performClick() }
            scenario.awaitTitles("filed")
            scenario.onActivity {
                assertEquals(context.getString(R.string.menu_notes), it.findViewById<MaterialToolbar>(R.id.toolbar).title.toString())
            }
            scenario.recreate()
            scenario.awaitTitles("filed")
            scenario.onActivity { assertEquals(true, chip(it, "Work").isChecked) }

            runBlocking { db.folderDao().delete(workFolder) }
            scenario.awaitTitles("plain", "late", "filed", "list", "secret")
        }
    }

    @Test
    fun cards_showDateFolderAndProgress_butNothingFromALockedNote() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.awaitTitles("plain", "late", "filed", "list", "secret")
            await("folder name") { var ok = false; scenario.onActivity { ok = texts(card(it, "filed")).contains("Work") }; ok }
            scenario.onActivity {
                assertEquals(
                    listOf("late", context.resources.getQuantityString(R.plurals.note_overdue_days, 2, 2)), texts(card(it, "late"))
                )
                assertEquals(listOf("list", context.getString(R.string.checklist_progress, 1, 2)), texts(card(it, "list")))
                assertEquals(listOf("secret", context.getString(R.string.note_locked_preview)), texts(card(it, "secret")))
                assertEquals(View.GONE, card(it, "secret").findViewById<View>(R.id.checklistProgress).visibility)
                assertEquals(listOf("plain", "text"), texts(card(it, "plain")))
            }
        }
    }

    private fun chip(activity: MainActivity, label: String): Chip {
        val group = activity.findViewById<ChipGroup>(R.id.filterGroup)
        return (0 until group.childCount).map { group.getChildAt(it) as Chip }.first { it.text.toString() == label }
    }

    private fun cards(activity: MainActivity): List<View> {
        val list = activity.findViewById<RecyclerView>(R.id.recyclerView)
        return (0 until list.childCount).map { list.getChildAt(it) }
    }

    private fun title(card: View) = card.findViewById<TextView>(R.id.titleView).text.toString()
    private fun card(activity: MainActivity, title: String) = cards(activity).first { title(it) == title }

    private fun texts(view: View): List<String> = when {
        view.visibility != View.VISIBLE -> emptyList()
        view is TextView -> listOf(view.text.toString())
        view is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun ActivityScenario<MainActivity>.awaitTitles(vararg expected: String) =
        await(expected.joinToString()) { var ok = false; onActivity { ok = cards(it).map(::title).toSet() == expected.toSet() }; ok }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for: $what" }
            Thread.sleep(50)
        }
    }
}
