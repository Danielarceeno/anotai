package com.example.notepad.data

import java.util.Calendar
import java.util.TimeZone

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

    /** [minutes] past midnight on the clock, on the day starting at [dayStart]. Not `dayStart +
     *  minutes`, which is an hour off after a DST transition earlier that day. */
    fun timeOfDay(dayStart: Long, minutes: Int): Long = Calendar.getInstance().apply {
        timeInMillis = dayStart
        set(Calendar.HOUR_OF_DAY, minutes / 60); set(Calendar.MINUTE, minutes % 60)
    }.timeInMillis

    /** The start in [to] of the calendar day that starts at [dayStart] in [from]. Anything that
     *  isn't a start-of-day in [from] (0 = "none", or a value already moved) is returned as is,
     *  so moving twice does no harm. */
    fun moveDay(dayStart: Long, from: TimeZone, to: TimeZone): Long {
        if (dayStart == 0L) return dayStart
        val old = Calendar.getInstance(from).apply { timeInMillis = dayStart }
        val isDayStart = (old.clone() as Calendar).run {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            timeInMillis == dayStart
        }
        if (!isDayStart) return dayStart
        return Calendar.getInstance(to).apply {
            clear()
            set(old.get(Calendar.YEAR), old.get(Calendar.MONTH), old.get(Calendar.DAY_OF_MONTH))
        }.timeInMillis
    }

    /** The start of the calendar day after the one [now] falls in, always later than [now].
     *  Re-normalized with [startOfDay] after stepping: where DST skips 00:00, that day starts at
     *  01:00, and [addDays] from there would carry the 01:00 over into the following day. */
    fun nextMidnight(now: Long): Long = startOfDay(addDays(startOfDay(now), 1))
}
