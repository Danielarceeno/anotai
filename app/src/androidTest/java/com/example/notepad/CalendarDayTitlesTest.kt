package com.example.notepad

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.DayMath
import com.example.notepad.data.Note
import com.example.notepad.ui.CalendarActivity
import com.example.notepad.ui.DayTitlesView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CalendarDayTitlesTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun resetState() = TestPrereqs.resetAppState()

    @Test
    fun todaysCell_showsTheTitles_pinnedFirst_withoutLeakingALockedNote() {
        val today = DayMath.startOfToday()
        runBlocking {
            val dao = AppDatabase.getInstance(context).noteDao()
            dao.insert(Note(title = "Finished", body = "", dueDate = today, completed = true))
            dao.insert(Note(title = "", body = "secret text", dueDate = today, passwordHash = "ab", passwordSalt = "cd"))
            dao.insert(Note(title = "Pinned", body = "", dueDate = today, pinned = true))
        }
        ActivityScenario.launch(CalendarActivity::class.java).use { scenario ->
            var cell: DayTitlesView? = null
            val deadline = System.currentTimeMillis() + 5000
            while (cell == null && System.currentTimeMillis() < deadline) {
                scenario.onActivity { a -> cell = find(a.findViewById(R.id.calendarGrid)) { it.titles.size == 3 } }
                Thread.sleep(50)
            }
            scenario.onActivity {
                val titles = cell!!.titles
                assertEquals("Pinned", titles.first().text)
                assertTrue(titles.single { it.text == "Finished" }.done)
                assertTrue(titles.any { it.text == context.getString(R.string.note_locked_preview) && !it.done })
                val spoken = generateSequence(cell as View) { it.parent as? View }
                    .firstNotNullOf { it.contentDescription }.toString()
                assertTrue(spoken, spoken.contains("Pinned"))
                assertFalse(spoken, spoken.contains("secret"))
            }
        }
    }

    private fun find(view: View, matches: (DayTitlesView) -> Boolean): DayTitlesView? = when (view) {
        is DayTitlesView -> view.takeIf(matches)
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it), matches) }
        else -> null
    }
}
