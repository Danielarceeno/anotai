package com.example.notepad.ui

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
}
