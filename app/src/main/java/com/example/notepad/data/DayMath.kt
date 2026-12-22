package com.example.notepad.data

import java.util.Calendar

/**
 * Start-of-day arithmetic shared by everything that works in "start-of-day millis" (the
 * convention [Note.dueDate] uses). Stepping a day forward/back goes through [Calendar.add], never
 * `+ 24 * 60 * 60 * 1000`: a day that contains a DST transition is 23 or 25 hours long, so adding
 * a fixed 24h lands an hour off midnight from then on -- and every exact-equality comparison
 * against a real start-of-day value ([RecurrenceUtils.occursOn], the holiday lookup, completion
 * tracking) silently stops matching.
 */
object DayMath {

    fun startOfToday(): Long = startOfDay(System.currentTimeMillis())

    fun startOfDay(millis: Long): Long = Calendar.getInstance().apply {
        timeInMillis = millis
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** [dayStart] moved by [days] calendar days (negative goes back), still at start-of-day. */
    fun addDays(dayStart: Long, days: Int): Long = Calendar.getInstance().apply {
        timeInMillis = dayStart
        add(Calendar.DAY_OF_MONTH, days)
    }.timeInMillis

    /** The start of the calendar day after the one [now] falls in, always later than [now].
     *  Re-normalized with [startOfDay] after stepping: where DST skips 00:00, that day starts at
     *  01:00, and [addDays] from there would carry the 01:00 over into the following day. */
    fun nextMidnight(now: Long): Long = startOfDay(addDays(startOfDay(now), 1))
}
