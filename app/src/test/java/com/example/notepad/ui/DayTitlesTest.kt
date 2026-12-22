package com.example.notepad.ui

import com.example.notepad.data.Holiday
import org.junit.Assert.assertEquals
import org.junit.Test

class DayTitlesTest {

    private fun shown(count: Int, available: Float) = DayTitlesView.visibleCount(count, available, line = 10f, more = 8f)

    @Test
    fun allTitles_whenTheyFit() {
        assertEquals(2, shown(2, 20f))
        assertEquals(1, shown(1, 10f))
    }

    @Test
    fun leavesRoomForTheRemainingCount() {
        assertEquals(1, shown(3, 20f)) // 2 bars would fit, but then "+1" wouldn't
        assertEquals(2, shown(3, 28f))
    }

    @Test
    fun noTitles_whenTheCellIsTooShort() {
        assertEquals(0, shown(1, 9f))
        assertEquals(0, shown(4, 17f))
        assertEquals(0, shown(4, 0f))
    }

    private fun nameLines(wanted: Int, notes: Int, available: Float) =
        DayTitlesView.holidayLineCount(wanted, notes, available, nameLine = 8f, noteLine = 10f, dots = 4f)

    @Test
    fun holidayTakesASecondLine_onlyWhenEveryNoteStillFits() {
        assertEquals(2, nameLines(2, notes = 0, available = 16f))
        assertEquals(2, nameLines(2, notes = 2, available = 36f))
        assertEquals(1, nameLines(2, notes = 2, available = 35f))
        assertEquals(1, nameLines(2, notes = 5, available = 40f))
    }

    @Test
    fun holidayGivesWay_whenNotEvenTheNotesDotsWouldFit() {
        assertEquals(1, nameLines(1, notes = 1, available = 12f))
        assertEquals(0, nameLines(1, notes = 1, available = 11f))
        assertEquals(1, nameLines(1, notes = 0, available = 8f))
        assertEquals(0, nameLines(1, notes = 0, available = 7f))
    }

    @Test
    fun holidayName_isShortenedOnlyWhenTheFullOneDoesNotFit() {
        val aparecida = Holiday("Nossa Senhora Aparecida", "Aparecida", Holiday.Kind.NATIONAL)
        fun lines(maxLines: Int, chars: Int) = DayTitlesView.holidayLines(aparecida, maxLines) { it.length <= chars }
        assertEquals(listOf("Nossa Senhora Aparecida"), lines(2, 23))
        assertEquals(listOf("Nossa Senhora", "Aparecida"), lines(2, 13))
        assertEquals(listOf("Aparecida"), lines(2, 10))
        assertEquals(listOf("Aparecida"), lines(1, 13))
    }

    @Test
    fun holidayName_thatNeverFits_keepsAllItsTextWithinTheLines() {
        val corpus = Holiday("Corpus Christi", "Corpus Christi", Holiday.Kind.OPTIONAL)
        assertEquals(listOf("Corpus Christi"), DayTitlesView.holidayLines(corpus, 1) { it.length <= 8 })
        assertEquals(listOf("Corpus", "Christi"), DayTitlesView.holidayLines(corpus, 2) { it.length <= 8 })
    }
}
