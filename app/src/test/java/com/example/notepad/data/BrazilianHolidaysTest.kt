package com.example.notepad.data

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Covers both the fixed-date holidays and the Easter-derived moveable ones (Carnaval,
 * Sexta-feira Santa, Corpus Christi) behind the Settings "Show Brazilian holidays" toggle --
 * the expected moveable dates below are the actual public dates for each year, not re-derived
 * from the same algorithm under test, so a wrong Easter calculation would actually be caught.
 */
class BrazilianHolidaysTest {

    private fun dayMillis(year: Int, month: Int, day: Int): Long =
        Calendar.getInstance().apply {
            set(year, month, day, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `fixed-date national holidays are recognized`() {
        assertEquals("Ano-Novo", BrazilianHolidays.on(dayMillis(2026, Calendar.JANUARY, 1))?.name)
        assertEquals("Tiradentes", BrazilianHolidays.on(dayMillis(2026, Calendar.APRIL, 21))?.name)
        assertEquals("Dia do Trabalho", BrazilianHolidays.on(dayMillis(2026, Calendar.MAY, 1))?.name)
        assertEquals("Independência do Brasil", BrazilianHolidays.on(dayMillis(2026, Calendar.SEPTEMBER, 7))?.name)
        assertEquals("Nossa Senhora Aparecida", BrazilianHolidays.on(dayMillis(2026, Calendar.OCTOBER, 12))?.name)
        assertEquals("Finados", BrazilianHolidays.on(dayMillis(2026, Calendar.NOVEMBER, 2))?.name)
        assertEquals("Proclamação da República", BrazilianHolidays.on(dayMillis(2026, Calendar.NOVEMBER, 15))?.name)
        assertEquals("Consciência Negra", BrazilianHolidays.on(dayMillis(2026, Calendar.NOVEMBER, 20))?.name)
        assertEquals("Natal", BrazilianHolidays.on(dayMillis(2026, Calendar.DECEMBER, 25))?.name)
    }

    @Test
    fun `moveable holidays match the real 2026 Easter calendar`() {
        // Easter Sunday 2026 is April 5.
        assertEquals("Páscoa", BrazilianHolidays.on(dayMillis(2026, Calendar.APRIL, 5))?.name)
        assertEquals("Sexta-feira Santa", BrazilianHolidays.on(dayMillis(2026, Calendar.APRIL, 3))?.name)
        assertEquals("Segunda de Carnaval", BrazilianHolidays.on(dayMillis(2026, Calendar.FEBRUARY, 16))?.name)
        assertEquals("Carnaval", BrazilianHolidays.on(dayMillis(2026, Calendar.FEBRUARY, 17))?.name)
        assertEquals("Quarta-feira de Cinzas", BrazilianHolidays.on(dayMillis(2026, Calendar.FEBRUARY, 18))?.name)
        assertEquals("Corpus Christi", BrazilianHolidays.on(dayMillis(2026, Calendar.JUNE, 4))?.name)
    }

    @Test
    fun `moveable holidays are recomputed for a different year, not cached across years`() {
        // Easter Sunday 2025 is April 20 -- a different year than the other tests here, so this
        // only passes if the per-year memoization in BrazilianHolidays actually keys on the year.
        assertEquals("Páscoa", BrazilianHolidays.on(dayMillis(2025, Calendar.APRIL, 20))?.name)
        assertEquals("Corpus Christi", BrazilianHolidays.on(dayMillis(2025, Calendar.JUNE, 19))?.name)
        // 2026's Páscoa should still be its own date, not 2025's leaking through the cache.
        assertEquals("Páscoa", BrazilianHolidays.on(dayMillis(2026, Calendar.APRIL, 5))?.name)
    }

    @Test
    fun `an ordinary weekday is not a holiday`() {
        assertNull(BrazilianHolidays.on(dayMillis(2026, Calendar.JANUARY, 2))?.name)
    }

    @Test
    fun `the day right after a holiday is not also flagged`() {
        assertNull(BrazilianHolidays.on(dayMillis(2026, Calendar.DECEMBER, 26))?.name)
    }

    @Test
    fun `Consciencia Negra is national only since 2024`() {
        // Lei 14.759 was signed on 21 December 2023, after that year's 20 November.
        assertNull(BrazilianHolidays.on(dayMillis(2023, Calendar.NOVEMBER, 20))?.name)
        assertEquals("Consciência Negra", BrazilianHolidays.on(dayMillis(2024, Calendar.NOVEMBER, 20))?.name)
    }

    @Test
    fun `moveable days survive an Easter Sunday that starts at 1 am`() {
        // Beirut's clocks skip midnight on the last Sunday of March, which in 2024 was Easter.
        val original = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Beirut"))
        try {
            assertEquals("Carnaval", BrazilianHolidays.on(dayMillis(2024, Calendar.FEBRUARY, 13))?.name)
            assertEquals("Sexta-feira Santa", BrazilianHolidays.on(dayMillis(2024, Calendar.MARCH, 29))?.name)
            assertEquals("Páscoa", BrazilianHolidays.on(dayMillis(2024, Calendar.MARCH, 31))?.name)
            assertEquals("Corpus Christi", BrazilianHolidays.on(dayMillis(2024, Calendar.MAY, 30))?.name)
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test
    fun `2026 matches the federal government's list`() {
        // Portaria MGI 11.460/2025.
        val byKind = (0 until 365)
            .mapNotNull { BrazilianHolidays.on(DayMath.addDays(dayMillis(2026, Calendar.JANUARY, 1), it)) }
            .groupBy({ it.kind }, { it.name })
        assertEquals(
            listOf(
                "Ano-Novo", "Sexta-feira Santa", "Tiradentes", "Dia do Trabalho", "Independência do Brasil",
                "Nossa Senhora Aparecida", "Finados", "Proclamação da República", "Consciência Negra", "Natal"
            ),
            byKind[Holiday.Kind.NATIONAL]
        )
        assertEquals(listOf("Segunda de Carnaval", "Carnaval", "Corpus Christi"), byKind[Holiday.Kind.OPTIONAL])
        assertEquals(listOf("Quarta-feira de Cinzas"), byKind[Holiday.Kind.OPTIONAL_UNTIL_14H])
        assertEquals(listOf("Páscoa"), byKind[Holiday.Kind.OBSERVANCE])
    }

    @Test
    fun `Tiradentes on Easter Sunday stays a national holiday`() {
        assertEquals("Tiradentes", BrazilianHolidays.on(dayMillis(2019, Calendar.APRIL, 21))?.name)
    }
}
