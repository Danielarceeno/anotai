package com.example.notepad.data

import java.util.Calendar
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [DayMath] exists so nothing steps between days with `+ 24 * 60 * 60 * 1000`: across a DST
 * transition that lands an hour off midnight, and every exact start-of-day comparison in the app
 * then stops matching. The [DayMath.addDays] tests below fail against that fixed-millis arithmetic.
 */
class DayMathTest {

    private lateinit var originalDefaultTimeZone: TimeZone

    @Before
    fun saveTimeZone() {
        originalDefaultTimeZone = TimeZone.getDefault()
    }

    @After
    fun restoreTimeZone() {
        TimeZone.setDefault(originalDefaultTimeZone)
    }

    private fun dayMillis(year: Int, month: Int, day: Int): Long =
        Calendar.getInstance().apply {
            set(year, month, day, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `addDays stays on start-of-day across a 23-hour day`() {
        // Auckland springs forward on Sunday 27 September 2026.
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"))
        val before = dayMillis(2026, Calendar.SEPTEMBER, 26)

        assertEquals(dayMillis(2026, Calendar.SEPTEMBER, 28), DayMath.addDays(before, 2))
        assertEquals(before, DayMath.addDays(dayMillis(2026, Calendar.SEPTEMBER, 28), -2))
    }

    @Test
    fun `Easter-derived holidays are found in a zone whose DST change falls between them and Easter`() {
        // Lisbon springs forward on 29 March 2026; Easter is 5 April, Carnaval 17 February. The
        // old `easter - 47 * 24h` put Carnaval at 23:00 on the 16th there, so the calendar's
        // lookup for the 17th (a start-of-day value) never found it.
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Lisbon"))

        assertEquals("Carnaval", BrazilianHolidays.on(dayMillis(2026, Calendar.FEBRUARY, 17))?.name)
        assertEquals("Sexta-feira Santa", BrazilianHolidays.on(dayMillis(2026, Calendar.APRIL, 3))?.name)
        assertEquals("Páscoa", BrazilianHolidays.on(dayMillis(2026, Calendar.APRIL, 5))?.name)
        assertEquals("Corpus Christi", BrazilianHolidays.on(dayMillis(2026, Calendar.JUNE, 4))?.name)
    }

    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            set(year, month, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `nextMidnight crosses month and year ends`() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))

        assertEquals(dayMillis(2027, Calendar.JANUARY, 1), DayMath.nextMidnight(millis(2026, Calendar.DECEMBER, 31, 23, 59)))
        assertEquals(dayMillis(2028, Calendar.FEBRUARY, 29), DayMath.nextMidnight(millis(2028, Calendar.FEBRUARY, 28, 12, 0)))
        assertEquals(dayMillis(2027, Calendar.MARCH, 1), DayMath.nextMidnight(millis(2027, Calendar.FEBRUARY, 28, 12, 0)))
    }

    @Test
    fun `nextMidnight at exactly midnight is the following day, and one milli earlier is that midnight`() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))
        val midnight = dayMillis(2026, Calendar.DECEMBER, 22)

        assertEquals(dayMillis(2026, Calendar.DECEMBER, 23), DayMath.nextMidnight(midnight))
        assertEquals(midnight, DayMath.nextMidnight(midnight - 1))
    }

    @Test
    fun `nextMidnight is right on 23-hour and 25-hour days`() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        val hour = 60 * 60 * 1000L
        val springForward = dayMillis(2026, Calendar.MARCH, 8)
        val fallBack = dayMillis(2026, Calendar.NOVEMBER, 1)

        assertEquals(springForward + 23 * hour, DayMath.nextMidnight(springForward))
        assertEquals(fallBack + 25 * hour, DayMath.nextMidnight(fallBack))
    }

    @Test
    fun `nextMidnight handles a day that has no midnight`() {
        // Sao Paulo skipped 00:00-01:00 on 4 November 2018, so that day began at 01:00.
        TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))
        val firstInstantOfThe4th = millis(2018, Calendar.NOVEMBER, 4, 1, 0)

        assertEquals(firstInstantOfThe4th, DayMath.nextMidnight(millis(2018, Calendar.NOVEMBER, 3, 22, 0)))
        // ...and the next one is back at 00:00, not carried over at 01:00.
        assertEquals(dayMillis(2018, Calendar.NOVEMBER, 5), DayMath.nextMidnight(firstInstantOfThe4th))
        assertEquals(dayMillis(2018, Calendar.NOVEMBER, 5), DayMath.nextMidnight(millis(2018, Calendar.NOVEMBER, 4, 15, 0)))
    }

    @Test
    fun `nextMidnight is always later than now and a start-of-day, all year, in awkward zones`() {
        // Santiago, Havana and Beirut change their clocks around midnight itself.
        for (zone in listOf("America/Santiago", "America/Havana", "Asia/Beirut", "Australia/Lord_Howe", "UTC")) {
            TimeZone.setDefault(TimeZone.getTimeZone(zone))
            var now = dayMillis(2026, Calendar.JANUARY, 1)
            repeat(366 * 48) {
                val next = DayMath.nextMidnight(now)
                assertTrue("$zone at $now", next > now && next - now <= 25 * 60 * 60 * 1000L)
                assertEquals("$zone at $now", DayMath.startOfDay(next), next)
                now += 30 * 60 * 1000L
            }
        }
    }
}
