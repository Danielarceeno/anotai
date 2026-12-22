package com.example.notepad.ui

import androidx.core.graphics.Insets
import org.junit.Assert.assertEquals
import org.junit.Test

/** [edgePadding]: who gives way to the system bars and the keyboard, on Android 15 and up. */
class EdgePaddingTest {

    private val bars = Insets.of(0, 80, 0, 48)
    private val keyboard = Insets.of(0, 0, 0, 900)

    @Test
    fun barsOfTheScreenTakeTheInsets_soTheirColorReachesTheEdge() {
        assertEquals(
            EdgePadding(root = Insets.NONE, topBar = 80, bottomBar = 48),
            edgePadding(bars, Insets.NONE, hasTopBar = true, hasBottomBar = true)
        )
    }

    @Test
    fun withoutBars_theRootTakesThem() {
        assertEquals(
            EdgePadding(root = bars, topBar = 0, bottomBar = 0),
            edgePadding(bars, Insets.NONE, hasTopBar = false, hasBottomBar = false)
        )
    }

    @Test
    fun openKeyboard_liftsTheScreenOnce_notOnTopOfTheNavigationBar() {
        assertEquals(
            EdgePadding(root = Insets.of(0, 0, 0, 900), topBar = 80, bottomBar = 0),
            edgePadding(bars, keyboard, hasTopBar = true, hasBottomBar = true)
        )
        assertEquals(900, edgePadding(bars, keyboard, hasTopBar = true, hasBottomBar = false).root.bottom)
    }

    @Test
    fun landscape_sidesGoToTheRoot() {
        val landscape = Insets.of(90, 60, 120, 0)
        assertEquals(
            EdgePadding(root = Insets.of(90, 0, 120, 0), topBar = 60, bottomBar = 0),
            edgePadding(landscape, Insets.NONE, hasTopBar = true, hasBottomBar = true)
        )
    }

    @Test
    fun olderAndroid_whereTheSystemAlreadyDidIt_changesNothing() {
        assertEquals(
            EdgePadding(root = Insets.NONE, topBar = 0, bottomBar = 0),
            edgePadding(Insets.NONE, Insets.NONE, hasTopBar = true, hasBottomBar = true)
        )
    }
}
