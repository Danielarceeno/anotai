package com.example.notepad.data

import java.util.Calendar
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A note's days are local midnights: without [NoteZone.moved] they match no day of the calendar
 *  once the phone is in another time zone. */
class NoteZoneTest {

    private lateinit var originalDefaultTimeZone: TimeZone
    private val saoPaulo = TimeZone.getTimeZone("America/Sao_Paulo")

    @Before
    fun saveTimeZone() {
        originalDefaultTimeZone = TimeZone.getDefault()
    }

    @After
    fun restoreTimeZone() {
        TimeZone.setDefault(originalDefaultTimeZone)
    }

    private fun day(zone: TimeZone, year: Int, month: Int, day: Int): Long =
        Calendar.getInstance(zone).apply { clear(); set(year, month, day) }.timeInMillis

    @Test
    fun `a note keeps its date in every zone, west, east and across the date line`() {
        val note = Note(title = "t", body = "", dueDate = day(saoPaulo, 2026, Calendar.DECEMBER, 25))
        for (id in listOf("America/Manaus", "Europe/Lisbon", "Asia/Tokyo", "Pacific/Auckland", "Pacific/Honolulu")) {
            val zone = TimeZone.getTimeZone(id)
            TimeZone.setDefault(zone)
            val christmas = day(zone, 2026, Calendar.DECEMBER, 25)

            assertTrue(id, RecurrenceUtils.occursOn(NoteZone.moved(note, saoPaulo, zone), christmas))
        }
    }

    @Test
    fun `the end of the repetition and the completed days move too`() {
        val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
        val note = Note(
            title = "t", body = "",
            dueDate = day(saoPaulo, 2026, Calendar.MARCH, 1),
            repetition = Note.REPEAT_DAILY,
            repeatUntil = day(saoPaulo, 2026, Calendar.MARCH, 9),
            completedDates = "${day(saoPaulo, 2026, Calendar.MARCH, 2)},${day(saoPaulo, 2026, Calendar.MARCH, 4)}"
        )

        val moved = NoteZone.moved(note, saoPaulo, tokyo)

        assertEquals(day(tokyo, 2026, Calendar.MARCH, 9), moved.repeatUntil)
        assertTrue(RecurrenceUtils.isCompletedOn(moved, day(tokyo, 2026, Calendar.MARCH, 4)))
        assertFalse(RecurrenceUtils.isCompletedOn(moved, day(tokyo, 2026, Calendar.MARCH, 3)))
    }

    @Test
    fun `moving again, or back, is safe`() {
        val lisbon = TimeZone.getTimeZone("Europe/Lisbon")
        val note = Note(title = "t", body = "", dueDate = day(saoPaulo, 2026, Calendar.JULY, 10))
        val moved = NoteZone.moved(note, saoPaulo, lisbon)

        assertEquals(moved, NoteZone.moved(moved, saoPaulo, lisbon))
        assertEquals(note, NoteZone.moved(moved, lisbon, saoPaulo))
    }

    @Test
    fun `a note without a date is left alone, even coming from GMT where 0 is a midnight`() {
        val note = Note(title = "t", body = "")
        assertEquals(note, NoteZone.moved(note, TimeZone.getTimeZone("GMT"), saoPaulo))
    }
}
