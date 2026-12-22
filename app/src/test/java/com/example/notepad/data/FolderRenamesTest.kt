package com.example.notepad.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Telling a folder renamed on another device apart from notes that were moved elsewhere. */
class FolderRenamesTest {

    private val now = 1_700_000_000_000L
    private val folders = listOf(Folder(id = 3, name = "Work"), Folder(id = 7, name = "Home"))

    private fun note(uuid: String, modified: Long, folderId: Long = 0) =
        Note(id = 1, title = "t", body = "", uuid = uuid, modifiedDate = modified, folderId = folderId)

    private fun renames(local: List<Note>, remote: Map<Note, String?>, folders: List<Folder> = this.folders) =
        BackupRefs.folderRenames(
            local, remote.keys.toList(), remote.entries.associate { (n, name) -> n.uuid to PortableRefs(name, null) }, folders
        )

    @Test
    fun `a rename made on another device is applied to the folder itself`() {
        val result = renames(
            local = listOf(note("a", now, 3), note("b", now + 60_000, 3)), // b was edited here meanwhile
            remote = mapOf(note("a", now + 1) to "Job", note("b", now + 1) to "Job")
        )
        assertEquals(mapOf(3L to "Job"), result.here)
        assertTrue(result.there.isEmpty())
    }

    @Test
    fun `a rename made here is applied to notes that arrive under the old name`() {
        val result = renames(listOf(note("a", now + 1, 3)), mapOf(note("a", now) to "Old work"))
        assertEquals(mapOf("Old work" to "Work"), result.there)
        assertTrue(result.here.isEmpty())
    }

    @Test
    fun `a note moved to another folder isn't a rename`() {
        val result = renames(listOf(note("a", now, 3)), mapOf(note("a", now + 60_000) to "Job"))
        assertEquals(BackupRefs.FolderRenames(emptyMap(), emptyMap()), result)
    }

    @Test
    fun `a name this device already has is never taken over`() {
        assertTrue(renames(listOf(note("a", now, 3)), mapOf(note("a", now + 1) to "Home")).here.isEmpty())
        // Two folders renamed to the same new name: one becomes it, the other's notes just move there.
        val both = renames(listOf(note("a", now, 3), note("b", now, 7)), mapOf(note("a", now + 1) to "All", note("b", now + 1) to "All"))
        assertEquals(1, both.here.size)
    }

    @Test
    fun `no folder, or a backup that doesn't say, means nothing`() {
        val local = listOf(note("a", now, 3), note("b", now, 3), note("c", now))
        val remote = mapOf(note("a", now + 1) to "", note("b", now + 1) to null, note("c", now + 1) to "Job")
        assertEquals(BackupRefs.FolderRenames(emptyMap(), emptyMap()), renames(local, remote))
    }
}
