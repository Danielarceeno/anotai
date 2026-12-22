package com.example.notepad.ui

import com.example.notepad.data.Note
import com.example.notepad.data.RecurrenceUtils

/** The one date a note card shows. [daysOverdue] is 0 unless the note is late and still open. */
data class NoteCardDate(val dayMillis: Long, val daysOverdue: Int) {
    companion object {
        /** A repeating note shows its next open occurrence, never "overdue": its first date is
         *  almost always in the past. Null when there is no date, or no occurrence left. */
        fun of(note: Note, today: Long): NoteCardDate? {
            if (note.dueDate == 0L) return null
            if (note.repetition != Note.REPEAT_NONE) {
                val doneToday = RecurrenceUtils.isCompletedOn(note, today)
                val from = if (doneToday) com.example.notepad.data.DayMath.addDays(today, 1) else today
                return RecurrenceUtils.nextOccurrenceOnOrAfter(note, maxOf(from, note.dueDate))
                    ?.let { NoteCardDate(it, 0) }
            }
            val late = note.dueDate < today && !note.completed
            // Rounded: a DST change makes one of the days 23 or 25 hours long.
            val days = if (late) Math.round((today - note.dueDate) / 86_400_000.0).toInt() else 0
            return NoteCardDate(note.dueDate, days)
        }
    }
}
