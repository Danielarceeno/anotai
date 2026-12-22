package com.example.notepad.data

import java.util.Calendar
import java.util.GregorianCalendar

/** [shortName] is for a calendar cell too narrow for [name]. */
data class Holiday(val name: String, val shortName: String, val kind: Kind) {
    enum class Kind {
        /** A national holiday by law. */
        NATIONAL,
        /** "Ponto facultativo": commonly taken off, but no federal law makes it a holiday. */
        OPTIONAL,
        /** The same, but only for the morning: work resumes at 14:00. */
        OPTIONAL_UNTIL_14H,
        /** A date worth showing that isn't a day off in itself. */
        OBSERVANCE
    }
}

/**
 * Brazilian national holidays, computed rather than hand-maintained per year: fixed-date ones are
 * trivial, and the moveable ones (Carnaval, Sexta-feira Santa, Corpus Christi) are derived from
 * Easter Sunday via the standard Gregorian algorithm, since Easter's date shifts every year.
 * Purely optional -- gated behind [com.example.notepad.ui.CalendarPrefs.isHolidaysEnabled], off by
 * default, since not every user wants Brazil-specific dates on their calendar.
 *
 * Which ones are [Holiday.Kind.NATIONAL] follows the federal government's yearly list (for 2026,
 * Portaria MGI 11.460/2025), itself based on Leis 662/1949, 6.802/1980, 10.607/2002 and
 * 14.759/2023. That list has Carnaval (Monday to Ash Wednesday) and Corpus Christi as
 * "ponto facultativo", and doesn't have Easter Sunday at all.
 */
object BrazilianHolidays {

    /** The holiday on the day that starts at [dayStart] (same convention as [Note.dueDate]), or
     *  null. Looked up by day of the year, not by millis: a day doesn't always start at 00:00
     *  (daylight saving can skip midnight), and this way the time zone never matters. */
    fun on(dayStart: Long): Holiday? {
        val day = Calendar.getInstance().apply { timeInMillis = dayStart }
        return holidaysForYear(day.get(Calendar.YEAR))[day.get(Calendar.DAY_OF_YEAR)]
    }

    /** Held as one object behind a single volatile field, so a reader can never see one year's
     *  number paired with another year's map. */
    private class Cached(val year: Int, val holidays: Map<Int, Holiday>)

    @Volatile private var cached: Cached? = null

    /** By day of the year. Memoized per year: the calendar grid's 42 cells would otherwise redo
     *  [easterSunday]'s arithmetic (and rebuild this map) up to 42 times for the same year. */
    private fun holidaysForYear(year: Int): Map<Int, Holiday> {
        cached?.takeIf { it.year == year }?.let { return it.holidays }
        val easter = easterSunday(year)
        val holidays = buildMap<Int, Holiday> {
            fun add(dayOfYear: Int, name: String, shortName: String = name, kind: Holiday.Kind = Holiday.Kind.NATIONAL) {
                put(dayOfYear, Holiday(name, shortName, kind))
            }

            // Easter and the days around it first: a fixed-date holiday on the same day
            // (Tiradentes on Easter Sunday or Good Friday) is the one that stays.
            add(easter - 48, "Segunda de Carnaval", "Carnaval", Holiday.Kind.OPTIONAL)
            add(easter - 47, "Carnaval", kind = Holiday.Kind.OPTIONAL)
            add(easter - 46, "Quarta-feira de Cinzas", "Cinzas", Holiday.Kind.OPTIONAL_UNTIL_14H)
            add(easter - 2, "Sexta-feira Santa", "Sexta Santa")
            add(easter, "Páscoa", kind = Holiday.Kind.OBSERVANCE)
            add(easter + 60, "Corpus Christi", kind = Holiday.Kind.OPTIONAL)

            add(dayOfYear(year, Calendar.JANUARY, 1), "Ano-Novo")
            add(dayOfYear(year, Calendar.APRIL, 21), "Tiradentes")
            add(dayOfYear(year, Calendar.MAY, 1), "Dia do Trabalho", "Trabalho")
            add(dayOfYear(year, Calendar.SEPTEMBER, 7), "Independência do Brasil", "Independ.")
            add(dayOfYear(year, Calendar.OCTOBER, 12), "Nossa Senhora Aparecida", "Aparecida")
            add(dayOfYear(year, Calendar.NOVEMBER, 2), "Finados")
            add(dayOfYear(year, Calendar.NOVEMBER, 15), "Proclamação da República", "República")
            // Lei 14.759, of December 2023. Only a municipal/state holiday before that.
            if (year >= 2024) {
                add(dayOfYear(year, Calendar.NOVEMBER, 20), "Consciência Negra", "Consc. Negra")
            }
            add(dayOfYear(year, Calendar.DECEMBER, 25), "Natal")
        }
        cached = Cached(year, holidays)
        return holidays
    }

    private fun dayOfYear(year: Int, month: Int, day: Int): Int =
        GregorianCalendar(year, month, day).get(Calendar.DAY_OF_YEAR)

    /**
     * The Anonymous Gregorian algorithm (aka Meeus/Jones/Butcher) for the date of Easter Sunday,
     * as a day of the year. [month]/[day] come out 1-based (3/4 = March/April); [dayOfYear]
     * takes a 0-based [Calendar] month, hence the `month - 1` below.
     */
    private fun easterSunday(year: Int): Int {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = (h + l - 7 * m + 114) % 31 + 1
        return dayOfYear(year, month - 1, day)
    }
}
