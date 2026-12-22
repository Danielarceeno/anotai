package com.example.notepad.notification

import com.example.notepad.data.DayMath
import com.example.notepad.data.Note
import com.example.notepad.data.RecurrenceUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderRulesTest {

    private val day = DayMath.startOfDay(1_790_000_000_000L)
    private val nextDay = DayMath.addDays(day, 1)
    private val once = Note(id = 1, title = "Pay rent", body = "", dueDate = day)
    private val daily = once.copy(id = 2, repetition = Note.REPEAT_DAILY)

    private fun at(hour: Int, minute: Int = 0) = day + (hour * 60 + minute) * 60_000L

    @Test
    fun `done on a recurring note completes only the day that was showing`() {
        val done = ReminderRules.markDone(daily, day)

        assertTrue(RecurrenceUtils.isCompletedOn(done, day))
        assertFalse(RecurrenceUtils.isCompletedOn(done, nextDay))
        assertFalse(done.completed)
        assertFalse(ReminderRules.isDue(done, day, nowMinutes = 600))
        assertTrue("still due tomorrow", ReminderRules.isDue(done, nextDay, nowMinutes = 600))
    }

    @Test
    fun `done changes nothing the second time, so it isn't saved as another edit`() {
        // Out of order on purpose: rewriting the list sorted would count as an edit.
        val done = daily.copy(completedDates = "$nextDay,$day")
        assertEquals(done, ReminderRules.markDone(done, day))
        val doneOnce = ReminderRules.markDone(once, day)
        assertTrue(doneOnce.completed)
        assertEquals(doneOnce, ReminderRules.markDone(doneOnce, day))
    }

    @Test
    fun `done ignores a note deleted or moved to another day since it was shown`() {
        val trashed = once.copy(activeState = Note.TRASHED)
        val moved = once.copy(dueDate = nextDay)
        val noDate = once.copy(dueDate = 0L)
        listOf(trashed, moved, noDate).forEach { assertEquals(it, ReminderRules.markDone(it, day)) }
    }

    @Test
    fun `the second half of a double tap doesn't complete the next note`() {
        assertTrue(ReminderRules.isDoubleTap(noteId = 2, previousId = 1, millisSincePrevious = 300))
        assertFalse("a deliberate tap", ReminderRules.isDoubleTap(2, 1, 1_500))
        assertFalse("same note: harmless", ReminderRules.isDoubleTap(1, 1, 300))
    }

    @Test
    fun `a snooze lasts an hour, whatever checks run meanwhile`() {
        val until = at(9) + ReminderRules.SNOOZE_MILLIS
        assertTrue(ReminderRules.isSnoozed(until, at(9)))
        assertTrue(ReminderRules.isSnoozed(until, at(9, 59)))
        assertFalse(ReminderRules.isSnoozed(until, at(10)))
        assertFalse("never snoozed", ReminderRules.isSnoozed(0L, at(9)))
        assertFalse("clock set back a day", ReminderRules.isSnoozed(until + 86_400_000L, at(9)))
    }

    @Test
    fun `only an exact time that arrives during the snooze ends it`() {
        val snoozedAtNine = at(9) + ReminderRules.SNOOZE_MILLIS
        fun ends(note: Note) = ReminderRules.endsSnooze(note, day, nowMinutes = 9 * 60 + 30, snoozedUntil = snoozedAtNine)

        assertTrue(ends(once.copy(reminderTimeMinutes = 9 * 60 + 30)))
        assertFalse("already came when it was snoozed", ends(once.copy(reminderTimeMinutes = 8 * 60)))
        assertFalse(
            "a range that had already started",
            ends(once.copy(reminderTimeMinutes = 8 * 60, reminderEndTimeMinutes = 17 * 60))
        )
        assertFalse("all day", ends(once))
        assertFalse("already done", ends(once.copy(reminderTimeMinutes = 9 * 60 + 30, completed = true)))
    }

    @Test
    fun `a time range is due only inside it`() {
        val ranged = once.copy(reminderTimeMinutes = 540, reminderEndTimeMinutes = 600)
        assertFalse(ReminderRules.isDue(ranged, day, 539))
        assertTrue(ReminderRules.isDue(ranged, day, 540))
        assertTrue(ReminderRules.isDue(ranged, day, 600))
        assertFalse(ReminderRules.isDue(ranged, day, 601))
    }
}
