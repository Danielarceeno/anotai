package com.example.notepad.notification

import com.example.notepad.data.Note
import com.example.notepad.data.NoteZone
import java.util.Calendar
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** When a note's own alarm goes off next ([NoteReminderScheduler.nextTrigger]). */
class NoteReminderTriggerTest {

    private lateinit var originalDefaultTimeZone: TimeZone

    @Before
    fun setTimeZone() {
        originalDefaultTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))
    }

    @After
    fun restoreTimeZone() {
        TimeZone.setDefault(originalDefaultTimeZone)
    }

    private fun at(month: Int, day: Int, hour: Int = 0, minute: Int = 0): Long =
        Calendar.getInstance().apply { clear(); set(2026, month, day, hour, minute) }.timeInMillis

    private fun note(due: Long, start: Int = 9 * 60, end: Int = -1, repetition: Int = Note.REPEAT_NONE) =
        Note(title = "t", body = "", dueDate = due, reminderTimeMinutes = start, reminderEndTimeMinutes = end, repetition = repetition)

    private fun next(note: Note, now: Long, fireIfOpen: Boolean = false) =
        NoteReminderScheduler.nextTrigger(note, now, fireIfOpen)

    @Test
    fun `due on the 25th at 9 stays the 25th at 9 after a time-zone change`() {
        val saoPaulo = TimeZone.getDefault()
        val note = note(at(Calendar.DECEMBER, 25))
        for (id in listOf("America/Manaus", "Europe/Lisbon", "Asia/Tokyo")) {
            val zone = TimeZone.getTimeZone(id)
            TimeZone.setDefault(zone)

            assertEquals(id, at(Calendar.DECEMBER, 25, 9), next(NoteZone.moved(note, saoPaulo, zone), at(Calendar.DECEMBER, 20, 15)))
        }
    }

    @Test
    fun `an alarm going off inside its own window doesn't set itself for right now again`() {
        val daily = note(at(Calendar.MAY, 1), end = 17 * 60, repetition = Note.REPEAT_DAILY)
        assertEquals(at(Calendar.MAY, 5, 9), next(daily, at(Calendar.MAY, 4, 9)))
        assertNull(next(note(at(Calendar.MAY, 4), end = 17 * 60), at(Calendar.MAY, 4, 9)))
    }

    @Test
    fun `a note saved inside its own window fires right away`() {
        val now = at(Calendar.MAY, 4, 12)
        assertEquals(now, next(note(at(Calendar.MAY, 4), end = 17 * 60), now, fireIfOpen = true))
    }

    @Test
    fun `a moment that has passed never fires late`() {
        val now = at(Calendar.MAY, 4, 12)
        assertNull(next(note(at(Calendar.MAY, 4)), now, fireIfOpen = true))
        assertNull(next(note(at(Calendar.MAY, 3)), now, fireIfOpen = true))
        assertNull(next(note(at(Calendar.MAY, 4), end = 11 * 60), now, fireIfOpen = true))
    }

    @Test
    fun `a clock set back brings today's reminder forward again`() {
        val note = note(at(Calendar.MAY, 1), repetition = Note.REPEAT_DAILY)
        assertEquals(at(Calendar.MAY, 5, 9), next(note, at(Calendar.MAY, 4, 10)))
        assertEquals(at(Calendar.MAY, 4, 9), next(note, at(Calendar.MAY, 4, 8)))
    }

    @Test
    fun `the time is the clock's on a day whose clocks change`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Lisbon")) // springs forward on 29 March 2026
        assertEquals(at(Calendar.MARCH, 29, 9), next(note(at(Calendar.MARCH, 29)), at(Calendar.MARCH, 28, 12)))
    }

    @Test
    fun `no exact time or no date means no alarm`() {
        assertNull(next(note(at(Calendar.MAY, 9), start = -1), at(Calendar.MAY, 4)))
        assertNull(next(note(0L), at(Calendar.MAY, 4)))
    }

    @Test
    fun `the window is open from its start to its end, only on a day the note falls on`() {
        val note = note(at(Calendar.MAY, 4), end = 17 * 60)
        assertFalse(NoteReminderScheduler.isWindowOpen(note, at(Calendar.MAY, 4, 8, 59)))
        assertTrue(NoteReminderScheduler.isWindowOpen(note, at(Calendar.MAY, 4, 9)))
        assertFalse(NoteReminderScheduler.isWindowOpen(note, at(Calendar.MAY, 4, 17)))
        assertFalse(NoteReminderScheduler.isWindowOpen(note, at(Calendar.MAY, 5, 12)))
        assertFalse(NoteReminderScheduler.isWindowOpen(note(at(Calendar.MAY, 4)), at(Calendar.MAY, 4, 12)))
    }
}
