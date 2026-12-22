package com.example.notepad

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isCompletelyDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.DayMath
import com.example.notepad.data.Note
import com.example.notepad.ui.CalendarActivity
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DayNotesPanelTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val today = DayMath.startOfToday()

    @get:Rule
    val permissionRule = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        GrantPermissionRule.grant()
    }

    @Before
    fun resetState() = TestPrereqs.resetAppState()

    private fun insert(vararg notes: Note) =
        runBlocking { notes.forEach { AppDatabase.getInstance(context).noteDao().insert(it) } }

    private fun openToday(block: () -> Unit) {
        val intent = Intent(context, CalendarActivity::class.java).putExtra(CalendarActivity.EXTRA_OPEN_TODAY, true)
        ActivityScenario.launch<CalendarActivity>(intent).use { block() }
    }

    private fun summary(done: Int, total: Int) =
        context.resources.getQuantityString(R.plurals.day_summary, total, done, total)

    @Test
    fun arrows_changeTheDayInPlace() {
        insert(
            Note(title = "For today", body = "", dueDate = today),
            Note(title = "For tomorrow", body = "", dueDate = DayMath.addDays(today, 1))
        )
        openToday {
            onView(withText("For today")).check(matches(isDisplayed()))
            onView(withId(R.id.nextDayButton)).perform(click())
            onView(withText("For tomorrow")).check(matches(isDisplayed()))
            onView(withText("For today")).check(doesNotExist())
            onView(withId(R.id.nextDayButton)).perform(click())
            onView(withId(R.id.daySummary)).check(matches(withText(R.string.day_empty)))
        }
    }

    @Test
    fun summary_followsTheToggle() {
        insert(Note(title = "One", body = "", dueDate = today))
        openToday {
            onView(withId(R.id.daySummary)).check(matches(withText(summary(0, 1))))
            onView(withContentDescription(R.string.mark_done)).perform(click())
            onView(withId(R.id.daySummary)).check(matches(withText(summary(1, 1))))
        }
    }

    /** The old dialog didn't scroll: on a busy day its last notes and its button were cut off. */
    @Test
    fun aBusyDay_scrolls_andKeepsTheAddButtonsOnScreen() {
        insert(*Array(30) { Note(title = "Note $it", body = "", dueDate = today) })
        openToday {
            onView(withId(R.id.addTextButton)).check(matches(isCompletelyDisplayed()))
            onView(withId(R.id.addChecklistButton)).check(matches(isCompletelyDisplayed()))
            onView(withText("Note 29")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Note 0")).perform(scrollTo()).check(matches(isDisplayed()))
        }
    }
}
