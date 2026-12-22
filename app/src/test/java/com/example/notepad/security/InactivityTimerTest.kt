package com.example.notepad.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Auto-lock used to count from the unlock itself, so it could kick in during active use. */
class InactivityTimerTest {

    private var now = 1_000L
    private val timer = InactivityTimer { now }

    private fun advanceMinutes(minutes: Int) {
        now += minutes * 60_000L
    }

    @Test
    fun `using the app keeps it unlocked past the window`() {
        timer.start()
        repeat(5) {
            advanceMinutes(4)
            timer.touch(5)
        }
        assertFalse("20 minutes since the unlock, but never 5 without activity", timer.isExpired(5))
    }

    @Test
    fun `it locks once the window passes without activity`() {
        timer.start()
        advanceMinutes(4)
        timer.touch(5)
        advanceMinutes(5)
        assertFalse("exactly at the limit", timer.isExpired(5))
        now += 1
        assertTrue(timer.isExpired(5))
    }

    @Test
    fun `activity after it locked doesn't unlock it`() {
        timer.start()
        advanceMinutes(6)
        timer.touch(5)
        assertTrue(timer.isExpired(5))
    }

    @Test
    fun `activity before any unlock doesn't unlock it, whatever the setting`() {
        timer.touch(5)
        timer.touch(SecurityPrefs.AUTO_LOCK_NEVER)
        assertTrue(timer.isExpired(5))
        assertTrue(timer.isExpired(SecurityPrefs.AUTO_LOCK_NEVER))
    }

    @Test
    fun `never doesn't expire once unlocked`() {
        timer.start()
        advanceMinutes(100_000)
        assertFalse(timer.isExpired(SecurityPrefs.AUTO_LOCK_NEVER))
    }

    @Test
    fun `zero minutes expires as soon as any time passes`() {
        timer.start()
        now += 1
        timer.touch(0)
        assertTrue(timer.isExpired(0))
    }
}
