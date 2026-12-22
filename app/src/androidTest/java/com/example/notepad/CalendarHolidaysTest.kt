package com.example.notepad

import android.Manifest
import android.content.Context
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.DatePicker
import androidx.lifecycle.Lifecycle
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.PickerActions
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withSubstring
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.Note
import com.example.notepad.ui.CalendarActivity
import com.example.notepad.ui.CalendarPrefs
import com.example.notepad.ui.DayTitlesView
import java.util.Calendar
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Feature test for the Settings "Show Brazilian holidays" toggle (off by default, see
 * CalendarPrefs/BrazilianHolidays): with it off, jumping to a known holiday's day shows a plain
 * date title; with it on, the holiday's name shows there and inside its day in the grid. Jumps to
 * the date via the month label's DatePickerDialog (CalendarActivity.showMonthPicker) rather than
 * swiping/paging there, since that's the one entry point that opens an arbitrary day's dialog
 * directly, regardless of what day the test actually runs on.
 */
@RunWith(AndroidJUnit4::class)
class CalendarHolidaysTest {

    private val permissionRule = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        GrantPermissionRule.grant()
    }
    private val activityRule = ActivityScenarioRule(CalendarActivity::class.java)

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain.outerRule(TestPrereqs.resetStateRule()).around(permissionRule).around(activityRule)

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun restoreDefault() {
        CalendarPrefs.setHolidaysEnabled(context, false)
    }

    @Test
    fun holidaysDisabledByDefault_christmasDayDialogHasNoHolidayName() {
        CalendarPrefs.setHolidaysEnabled(context, false)
        jumpToDate(2026, Calendar.DECEMBER, 25)

        onView(withId(R.id.dayTitle)).check(matches(isDisplayed()))
        onView(withSubstring("Natal")).check(doesNotExist())
    }

    @Test
    fun enablingHolidays_showsTheHolidayNameInTheDayDialogTitle() {
        CalendarPrefs.setHolidaysEnabled(context, true)
        jumpToDate(2026, Calendar.DECEMBER, 25)

        onView(withSubstring("Natal")).check(matches(isDisplayed()))
    }

    @Test
    fun enablingHolidays_aMoveableHolidayIsAlsoRecognized() {
        // Carnaval 2026 is Feb 17 -- only passes if the toggle is actually wired through to
        // BrazilianHolidays' Easter-derived dates, not just its fixed-date ones.
        CalendarPrefs.setHolidaysEnabled(context, true)
        jumpToDate(2026, Calendar.FEBRUARY, 17)

        onView(withSubstring("Carnaval")).check(matches(isDisplayed()))
        // Not a national holiday by law, and the panel says so.
        onView(withText(context.getString(R.string.holiday_optional, "Carnaval"))).check(matches(isDisplayed()))
    }

    @Test
    fun enablingHolidays_anOrdinaryDayStillHasNoHolidayName() {
        CalendarPrefs.setHolidaysEnabled(context, true)
        jumpToDate(2026, Calendar.JANUARY, 2)

        onView(withId(R.id.dayTitle)).check(matches(isDisplayed()))
        onView(withSubstring("Natal")).check(doesNotExist())
        onView(withSubstring("Carnaval")).check(doesNotExist())
    }

    @Test
    fun changingTheSetting_updatesTheGridOnReturningToTheCalendar() {
        CalendarPrefs.setHolidaysEnabled(context, false)
        jumpToDate(2026, Calendar.DECEMBER, 25)
        assertEquals(emptyList<String>(), gridHolidays())

        // What going to Settings and back does: this screen stops, but is never recreated.
        activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        CalendarPrefs.setHolidaysEnabled(context, true)
        activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals(listOf("Natal", "Ano-Novo"), gridHolidays())

        activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        CalendarPrefs.setHolidaysEnabled(context, false)
        activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals(emptyList<String>(), gridHolidays())
    }

    @Test
    fun holidayInTheGrid_isNotCountedAsANote_isReadOnce_andDimsOutsideTheMonth() {
        val christmas = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 25, 0, 0, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        runBlocking {
            AppDatabase.getInstance(context).noteDao().insert(Note(title = "Dinner", body = "", dueDate = christmas))
        }
        CalendarPrefs.setHolidaysEnabled(context, true)
        jumpToDate(2026, Calendar.DECEMBER, 25)

        val deadline = System.currentTimeMillis() + 5000
        while (holidayCells().first().titles.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        val (natal, newYear) = holidayCells()
        activityRule.scenario.onActivity {
            assertEquals(listOf("Dinner"), natal.titles.map { it.text })
            val spoken = generateSequence(natal as View) { it.parent as? View }
                .firstNotNullOf { it.contentDescription }.toString()
            assertTrue(spoken, spoken.endsWith(", Natal, Dinner"))
            assertEquals(1f, natal.alpha)
            assertTrue("January 1 belongs to the next month", newYear.alpha < 1f)
        }
    }

    private fun gridHolidays(): List<String> = holidayCells().map { it.holiday!!.name }

    private fun holidayCells(): List<DayTitlesView> {
        var cells = emptyList<DayTitlesView>()
        activityRule.scenario.onActivity { activity ->
            cells = dayTitlesIn(activity.findViewById(R.id.calendarGrid)).filter { it.holiday != null }
        }
        return cells
    }

    private fun dayTitlesIn(view: View): List<DayTitlesView> = when (view) {
        is DayTitlesView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { dayTitlesIn(view.getChildAt(it)) }
        else -> emptyList()
    }

    /** [month] is a [Calendar] constant (0-based); [PickerActions.setDate] wants 1-based. */
    private fun jumpToDate(year: Int, month: Int, day: Int) {
        onView(withId(R.id.monthLabel)).perform(click())
        onView(isAssignableFrom(DatePicker::class.java)).perform(PickerActions.setDate(year, month + 1, day))
        onView(withId(android.R.id.button1)).perform(click())
    }
}
