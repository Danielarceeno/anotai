package com.example.notepad.ui

import com.example.notepad.data.DayMath
import com.example.notepad.data.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class NoteCardTest {

    private val today = DayMath.startOfDay(1_790_000_000_000L)
    private fun day(offset: Int) = DayMath.addDays(today, offset)
    private fun note(due: Long, repetition: Int = Note.REPEAT_NONE) =
        Note(title = "n", body = "", dueDate = due, repetition = repetition)

    @Test
    fun noDate_showsNothing() = assertNull(NoteCardDate.of(note(0L), today))

    @Test
    fun openNoteInThePast_countsTheDaysLate() {
        assertEquals(NoteCardDate(day(-2), 2), NoteCardDate.of(note(day(-2)), today))
        assertEquals(NoteCardDate(day(-200), 200), NoteCardDate.of(note(day(-200)), today))
    }

    @Test
    fun todayFutureOrDone_isNotLate() {
        assertEquals(0, NoteCardDate.of(note(today), today)!!.daysOverdue)
        assertEquals(0, NoteCardDate.of(note(day(3)), today)!!.daysOverdue)
        assertEquals(0, NoteCardDate.of(note(day(-2)).copy(completed = true), today)!!.daysOverdue)
    }

    @Test
    fun repeatingNote_showsItsNextOpenOccurrence_neverLate() {
        val weekly = note(day(-7), Note.REPEAT_WEEKLY)
        assertEquals(NoteCardDate(today, 0), NoteCardDate.of(weekly, today))
        assertEquals(NoteCardDate(day(7), 0), NoteCardDate.of(weekly.copy(completedDates = "$today"), today))
        assertEquals(NoteCardDate(day(400), 0), NoteCardDate.of(note(day(400), Note.REPEAT_WEEKLY), today))
        assertNull(NoteCardDate.of(weekly.copy(repeatUntil = day(-1)), today))
    }

    /** The colors are copied from values/ and values-night/colors.xml. */
    @Test
    fun cardText_isReadableOnEveryNoteColor_inBothThemes() {
        val palette = listOf(0xE7473C, 0xF2A33E, 0xFBE63B, 0x5BAF4A, 0x2F72C5, 0xB4409A, 0x1A1A1A, 0x9E9E9E)
        val customExtremes = listOf(0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0x00FFFF, 0xFF00FF, 0xFFFF00)
        val light = 0xFFFFFF to listOf(0x1A1A1A, 0x4A4F54, 0xA3201A)
        val dark = 0x1C1C1C to listOf(0xF0F0F0, 0xC4C9CC, 0xFFB0A8)
        for ((surface, texts) in listOf(light, dark)) for (color in palette + customExtremes) for (text in texts) {
            val ratio = contrast(NoteColors.cardTint(surface, color), text)
            assertTrue("%06X on %06X card: %.2f".format(text, color, ratio), ratio >= 4.5)
        }
    }

    private fun luminance(c: Int): Double {
        fun channel(shift: Int): Double {
            val v = (c shr shift and 0xFF) / 255.0
            return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    private fun contrast(a: Int, b: Int): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }
}
