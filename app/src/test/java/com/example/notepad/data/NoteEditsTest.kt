package com.example.notepad.data

import com.example.notepad.data.drive.DriveBackupHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pinning, bulk-moving and ticking things off from the calendar used to keep the old
 *  modifiedDate, so the Drive merge on another device saw nothing newer and ignored them. */
class NoteEditsTest {

    private val original = Note(id = 1, title = "Milk", body = "", uuid = "a", modifiedDate = 1_000L)

    @Test
    fun `an edit wins the merge on another device that still has the old copy`() {
        val edited = NoteEdits.stamped(original, original.copy(pinned = true), now = 2_000L)!!

        val otherDevice = original.copy(id = 77)
        val merged = DriveBackupHelper.mergeByUuid(local = listOf(otherDevice), remote = listOf(edited)).notes.single()

        assertTrue(merged.pinned)
        assertEquals("applied to the other device's own row", 77L, merged.id)
        assertEquals(2_000L, edited.modifiedDate)
    }

    @Test
    fun `an edit still wins when the note was last saved by a device whose clock runs ahead`() {
        val fromTheFuture = original.copy(modifiedDate = 9_000L)

        val edited = NoteEdits.stamped(fromTheFuture, fromTheFuture.copy(folderId = 3), now = 2_000L)!!

        assertTrue(edited.modifiedDate > fromTheFuture.modifiedDate)
    }

    @Test
    fun `a no-op edit writes nothing, so it can't beat a real edit made elsewhere`() {
        assertNull(NoteEdits.stamped(original, original.copy(pinned = false), now = 2_000L))
    }

    @Test
    fun `saving an editor opened before the note was marked done keeps it done`() {
        val typedInTheEditor = original.copy(title = "Milk and eggs")
        val markedDoneMeanwhile = original.copy(completed = true, completedDates = "5")

        val saved = NoteEdits.withCompletionOf(typedInTheEditor, markedDoneMeanwhile)

        assertEquals(typedInTheEditor.copy(completed = true, completedDates = "5"), saved)
        assertEquals("a row that's gone changes nothing", typedInTheEditor, NoteEdits.withCompletionOf(typedInTheEditor, null))
    }
}
