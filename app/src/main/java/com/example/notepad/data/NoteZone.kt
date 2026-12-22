package com.example.notepad.data

import android.content.Context
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A note's days ([Note.dueDate], [Note.repeatUntil], [Note.completedDates]) are stored as local
 * midnights, so they only mean a calendar day in the time zone they were written in: in any other
 * one they match no day at all, and the note leaves the calendar and never reminds. This remembers
 * that zone and, when the device's changes, moves every stored day to the same date in the new one.
 */
object NoteZone {
    private const val PREFS_NAME = "note_zone_prefs"
    private const val KEY_ZONE = "zone"

    private val mutex = Mutex()

    /** Brings the stored days to the device's current zone. True if any note changed, in which
     *  case its alarm has to be set again. Cheap when the zone is still the same. */
    suspend fun update(context: Context): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val current = TimeZone.getDefault()
            val stored = prefs.getString(KEY_ZONE, null)
            if (stored == current.id) return@withLock false
            val db = AppDatabase.getInstance(context)
            val changed = stored != null &&
                NoteRepository(db.noteDao(), context.applicationContext, db.noteTombstoneDao())
                    .moveDays(TimeZone.getTimeZone(stored), current)
            // Last: if this is interrupted before here it all runs again, which is harmless.
            prefs.edit().putString(KEY_ZONE, current.id).commit()
            changed
        }
    }

    /** [note] with its days on the same dates in [to] as they were in [from]. */
    fun moved(note: Note, from: TimeZone, to: TimeZone): Note = note.copy(
        dueDate = DayMath.moveDay(note.dueDate, from, to),
        repeatUntil = DayMath.moveDay(note.repeatUntil, from, to),
        completedDates = if (note.completedDates.isBlank()) note.completedDates else {
            note.completedDates.split(",").joinToString(",") { day ->
                day.trim().toLongOrNull()?.let { DayMath.moveDay(it, from, to).toString() } ?: day
            }
        }
    )
}
