package com.example.notepad.notification

import com.example.notepad.data.Note
import com.example.notepad.data.RecurrenceUtils

/** What the reminder notification lists, and what its two buttons do, without the Android parts
 *  so it can be unit-tested. Days are start-of-day millis, like [Note.dueDate]. */
object ReminderRules {
    const val SNOOZE_MILLIS = 60 * 60 * 1000L
    private const val DOUBLE_TAP_MILLIS = 1000L

    /** Due on [dayStart], still open, and inside its time range if it has one. */
    fun isDue(note: Note, dayStart: Long, nowMinutes: Int): Boolean =
        note.activeState == Note.ACTIVE && RecurrenceUtils.occursOn(note, dayStart) &&
            !RecurrenceUtils.isCompletedOn(note, dayStart) && isWithinReminderWindow(note, nowMinutes)

    /** Only a note with an explicit end time (a range, e.g. 9am-5pm) is restricted to showing
     *  while the current time of day falls inside it. "All day" (-1) and a plain single-instant
     *  reminder (a start time but no end) keep the existing behavior of showing all day once
     *  due, unaffected by what time it currently is. */
    private fun isWithinReminderWindow(note: Note, nowMinutes: Int): Boolean {
        if (note.reminderEndTimeMinutes < 0) return true
        return nowMinutes in note.reminderTimeMinutes..note.reminderEndTimeMinutes
    }

    /** [note] done on [dayStart], the day the notification was showing. Unchanged if that no longer
     *  makes sense: already done, in the trash, or moved to another date in the meantime. */
    fun markDone(note: Note, dayStart: Long): Note =
        if (note.activeState != Note.ACTIVE || !RecurrenceUtils.occursOn(note, dayStart) ||
            RecurrenceUtils.isCompletedOn(note, dayStart)
        ) note else RecurrenceUtils.withCompletion(note, dayStart, completed = true)

    /** True for the second half of a double tap on "Done": by the time it lands, the button may
     *  already be the next note's, which the user hasn't even read yet. */
    fun isDoubleTap(noteId: Long, previousId: Long, millisSincePrevious: Long): Boolean =
        noteId != previousId && millisSincePrevious in 0 until DOUBLE_TAP_MILLIS

    /** The upper limit ignores a snooze left in the far future by the clock being set back. */
    fun isSnoozed(snoozedUntil: Long, now: Long): Boolean =
        now < snoozedUntil && snoozedUntil - now <= SNOOZE_MILLIS

    /** A note set for an exact time that arrives during the snooze is still announced on time;
     *  one whose time had already come was part of what the user snoozed. */
    fun endsSnooze(note: Note, dayStart: Long, nowMinutes: Int, snoozedUntil: Long): Boolean =
        note.reminderTimeMinutes >= 0 && isDue(note, dayStart, nowMinutes) &&
            dayStart + note.reminderTimeMinutes * 60_000L > snoozedUntil - SNOOZE_MILLIS
}
