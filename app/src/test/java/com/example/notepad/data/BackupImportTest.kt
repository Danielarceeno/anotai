package com.example.notepad.data

import com.example.notepad.data.drive.DriveBackupHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Importing a JSON backup used to insert every note unconditionally, duplicating whatever was
 *  already on the device. */
class BackupImportTest {

    private val now = 10_000L

    private fun note(uuid: String, modified: Long, id: Long = 0, title: String = "t", state: Int = Note.ACTIVE) =
        Note(id = id, title = title, body = "", uuid = uuid, modifiedDate = modified, activeState = state)

    private fun plan(imported: List<Note>, existing: List<Note> = emptyList(), tombstones: Map<String, Long> = emptyMap()) =
        BackupImport.plan(imported, existing, tombstones, now)

    @Test
    fun `an unknown note is inserted with its own date`() {
        val change = plan(listOf(note("a", 100, id = 55))).single()

        assertEquals(note("a", 100, id = 0), change.note)
    }

    @Test
    fun `importing the same notes again changes nothing`() {
        val notes = listOf(note("a", 100), note("b", 200))
        val stored = notes.mapIndexed { i, n -> n.copy(id = i + 1L) }

        assertTrue(plan(notes, stored).isEmpty())
    }

    @Test
    fun `a newer imported copy updates the existing row`() {
        val change = plan(listOf(note("a", 300, title = "new")), listOf(note("a", 100, id = 7, title = "old"))).single()

        assertEquals(note("a", 300, id = 7, title = "new"), change.note)
    }

    @Test
    fun `an older imported copy doesn't overwrite a newer local edit`() {
        assertTrue(plan(listOf(note("a", 100)), listOf(note("a", 300, id = 7, title = "edited"))).isEmpty())
    }

    @Test
    fun `duplicate uuids within one file collapse into the newest copy`() {
        val change = plan(listOf(note("a", 100, title = "old"), note("a", 300, title = "new"), note("a", 200))).single()

        assertEquals("new", change.note.title)
    }

    @Test
    fun `a trashed note comes back to its own row and survives the next Drive merge`() {
        val tombstones = mapOf("a" to 5_000L)
        val trashed = note("a", 100, id = 7, state = Note.TRASHED)

        val change = plan(listOf(note("a", 100)), listOf(trashed), tombstones).single()

        assertEquals(7L, change.note.id)
        assertEquals(Note.ACTIVE, change.note.activeState)
        assertTrue(change.clearTombstone)
        // The Drive file still carries the tombstone even after the local one is cleared.
        val merge = DriveBackupHelper.mergeByUuid(listOf(change.note), emptyList(), tombstones)
        assertEquals(listOf(change.note), merge.notes)
    }

    @Test
    fun `a trashed note keeps its own content when that is newer than the backup`() {
        val trashed = note("a", 300, id = 7, title = "edited after the backup", state = Note.TRASHED)

        assertEquals("edited after the backup", plan(listOf(note("a", 100)), listOf(trashed)).single().note.title)
    }

    @Test
    fun `a permanently deleted note comes back and survives the next Drive merge`() {
        // Deleted under a clock running ahead of ours: "now" alone wouldn't outrank it.
        val tombstones = mapOf("a" to now + 500)

        val change = plan(listOf(note("a", 100)), tombstones = tombstones).single()

        assertEquals(0L, change.note.id)
        assertTrue(change.clearTombstone)
        assertTrue(DriveBackupHelper.mergeByUuid(listOf(change.note), emptyList(), tombstones).locallyDeletedIds.isEmpty())
    }

    @Test
    fun `an active row is preferred over a trashed one left with the same uuid`() {
        val existing = listOf(note("a", 900, id = 1, state = Note.TRASHED), note("a", 100, id = 2))

        assertTrue(plan(listOf(note("a", 100)), existing).isEmpty())
    }

    @Test
    fun `a note from a backup without uuids is recognized by its content and date`() {
        val old = note(BackupImport.legacyUuid("{}", 0), 100, title = "from before uuids")
        val local = old.copy(id = 7, uuid = java.util.UUID.randomUUID().toString())

        assertTrue(plan(listOf(old), listOf(local)).isEmpty())
        assertEquals(0L, plan(listOf(old), listOf(local.copy(title = "another note"))).single().note.id)
    }

    @Test
    fun `notes with a real uuid are never matched by content`() {
        val local = note(java.util.UUID.randomUUID().toString(), 100, id = 7)
        val twin = local.copy(id = 0, uuid = java.util.UUID.randomUUID().toString())

        assertEquals(twin, plan(listOf(twin), listOf(local)).single().note)
    }

    @Test
    fun `identical notes in an old backup stay separate`() {
        val twins = listOf(note(BackupImport.legacyUuid("{}", 0), 100), note(BackupImport.legacyUuid("{}", 1), 100))
        assertEquals(2, plan(twins).size)

        val oneLeft = listOf(twins[0].copy(id = 1, uuid = "x"))
        assertEquals("one is already here, the other isn't", 1, plan(twins, oneLeft).size)
    }

    @Test
    fun `legacy uuids are repeatable per file position`() {
        assertEquals(BackupImport.legacyUuid("{}", 0), BackupImport.legacyUuid("{}", 0))
        assertNotEquals(BackupImport.legacyUuid("{}", 0), BackupImport.legacyUuid("{}", 1))
    }
}
