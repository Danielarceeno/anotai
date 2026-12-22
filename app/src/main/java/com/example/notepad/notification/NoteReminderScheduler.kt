package com.example.notepad.notification

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.DayMath
import com.example.notepad.data.Note
import com.example.notepad.data.NoteRepository
import com.example.notepad.data.RecurrenceUtils

/**
 * On top of the existing once-a-day 9am catch-all ([ReminderScheduler]/[DailyReminderReceiver]),
 * schedules an exact-time alarm for a single note's next occurrence (see
 * [Note.reminderTimeMinutes]). Each note gets its own [PendingIntent] keyed by its id, so
 * scheduling or cancelling one note's alarm never touches another's.
 */
object NoteReminderScheduler {

    /** Cancels any previous alarm for this note, then schedules its next occurrence if it has an
     *  exact reminder time. Safe to call every time a note is saved, whether or not it actually
     *  has one -- the no-op case (no due date, or "all day") just leaves it cancelled.
     *  [fireIfOpen]: see [nextTrigger]. */
    fun schedule(context: Context, note: Note, fireIfOpen: Boolean = true) {
        cancel(context, note.id)
        val trigger = nextTrigger(note, System.currentTimeMillis(), fireIfOpen) ?: return

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = pendingIntent(context, note.id)
        val canUseExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        if (canUseExact) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pendingIntent)
        } else {
            // No "Alarms & reminders" permission: still far more reliable than an inexact
            // repeating alarm since it's allowed to fire during Doze.
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pendingIntent)
        }
    }

    /** Sets every note's alarm again, for when they were lost or the clock they follow changed.
     *  Never fires one right away; returns whether a reminder window is open right now, which the
     *  caller can answer with a single notification instead of one per note. */
    suspend fun rescheduleAll(context: Context): Boolean {
        val db = AppDatabase.getInstance(context)
        val notes = NoteRepository(db.noteDao(), context.applicationContext, db.noteTombstoneDao())
            .getAllReminders().filter { it.reminderTimeMinutes >= 0 }
        notes.forEach { schedule(context, it, fireIfOpen = false) }
        val now = System.currentTimeMillis()
        return notes.any { isWindowOpen(it, now) && !RecurrenceUtils.isCompletedOn(it, DayMath.startOfDay(now)) }
    }

    /**
     * When [note]'s alarm should go off next, or null if it has none (left). If today's start time
     * has passed but its end time hasn't, that is [now] with [fireIfOpen] -- a note just saved in
     * the middle of its own window -- and the next occurrence without it. The alarm itself must use
     * the latter: it goes off with the window open, so "right now" would repeat until the window ends.
     */
    fun nextTrigger(note: Note, now: Long, fireIfOpen: Boolean): Long? {
        if (note.reminderTimeMinutes < 0 || note.dueDate == 0L) return null
        val todayStart = DayMath.startOfDay(now)
        val day = RecurrenceUtils.nextOccurrenceOnOrAfter(note, todayStart) ?: return null
        val trigger = DayMath.timeOfDay(day, note.reminderTimeMinutes)
        if (trigger > now) return trigger
        if (fireIfOpen && isWindowOpen(note, now)) return now
        return RecurrenceUtils.nextOccurrenceOnOrAfter(note, DayMath.addDays(todayStart, 1))
            ?.let { DayMath.timeOfDay(it, note.reminderTimeMinutes) }
    }

    /** Only a reminder with an end time has a window; a single instant has just passed. */
    fun isWindowOpen(note: Note, now: Long): Boolean {
        if (note.reminderTimeMinutes < 0 || note.reminderEndTimeMinutes < 0) return false
        val today = DayMath.startOfDay(now)
        return RecurrenceUtils.occursOn(note, today) &&
            DayMath.timeOfDay(today, note.reminderTimeMinutes) <= now &&
            now < DayMath.timeOfDay(today, note.reminderEndTimeMinutes)
    }

    fun cancel(context: Context, noteId: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(pendingIntent(context, noteId))
    }

    private fun pendingIntent(context: Context, noteId: Long): PendingIntent {
        val intent = Intent(context, NoteReminderReceiver::class.java)
            .putExtra(NoteReminderReceiver.EXTRA_NOTE_ID, noteId)
        return PendingIntent.getBroadcast(
            context,
            requestCode(noteId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    // PendingIntent request codes are Ints; Room's autoincrement row ids fit comfortably within
    // that range for any realistic personal notes database, so a direct truncation is fine here.
    private fun requestCode(noteId: Long): Int = noteId.toInt()
}
