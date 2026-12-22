package com.example.notepad.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** [ChecklistItem.withPending]: text left in the "add item" row must be saved, exactly once. */
class ChecklistItemPendingTest {

    private val milk = ChecklistItem("Milk", checked = true)

    @Test
    fun pendingText_isSavedAsALastUncheckedItem() {
        assertEquals("[x] Milk\n[ ] Eggs", ChecklistItem.serialize(ChecklistItem.withPending(listOf(milk), "Eggs")))
    }

    @Test
    fun onlyPendingText_isEnoughToSaveSomething() {
        assertEquals(listOf(ChecklistItem("Eggs", false)), ChecklistItem.withPending(emptyList(), "Eggs"))
    }

    @Test
    fun savingTheSameScreenTwice_addsThePendingTextOnce() {
        val onScreen = mutableListOf(milk)
        val first = ChecklistItem.withPending(onScreen, "Eggs")
        val second = ChecklistItem.withPending(onScreen, "Eggs")

        assertEquals(2, second.size)
        assertEquals(first, second)
        assertEquals("the on-screen items must not change", listOf(milk), onScreen)
    }

    @Test
    fun blankPendingText_addsNothing() {
        assertEquals(listOf(milk), ChecklistItem.withPending(listOf(milk), ""))
        assertEquals(emptyList<ChecklistItem>(), ChecklistItem.withPending(emptyList(), "   "))
    }
}
