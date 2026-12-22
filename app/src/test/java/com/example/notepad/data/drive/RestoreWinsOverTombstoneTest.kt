package com.example.notepad.data.drive

import com.example.notepad.data.Note
import com.example.notepad.data.NoteRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A note restored from the trash after its tombstone already reached Drive: every later sync
 *  gets that tombstone back, so only the restored note's own modifiedDate can keep it alive. */
class RestoreWinsOverTombstoneTest {

    private val deletedAt = 5_000L
    private val trashed = Note(id = 1, title = "t", body = "", modifiedDate = 1_000L, uuid = "u")

    private fun restoredAt(now: Long) =
        trashed.copy(modifiedDate = NoteRepository.restoredModifiedDate(trashed.modifiedDate, deletedAt, now))

    @Test
    fun `the device that restored it keeps it`() {
        val result = DriveBackupHelper.mergeByUuid(listOf(restoredAt(9_000L)), emptyList(), mapOf("u" to deletedAt))
        assertEquals(1, result.notes.size)
        assertTrue(result.locallyDeletedIds.isEmpty())
    }

    @Test
    fun `another device that had already deleted it gets it back`() {
        val result = DriveBackupHelper.mergeByUuid(emptyList(), listOf(restoredAt(9_000L)), mapOf("u" to deletedAt))
        assertEquals(1, result.notes.size)
    }

    @Test
    fun `it still wins when undone in the same millisecond or by a clock running behind`() {
        for (now in listOf(deletedAt, deletedAt - 3_000L)) {
            val result = DriveBackupHelper.mergeByUuid(listOf(restoredAt(now)), emptyList(), mapOf("u" to deletedAt))
            assertEquals("now=$now", 1, result.notes.size)
        }
    }

    @Test
    fun `modifiedDate never goes backwards`() {
        assertEquals(8_000L, NoteRepository.restoredModifiedDate(modifiedDate = 8_000L, deletedAt = null, now = 7_000L))
    }
}
