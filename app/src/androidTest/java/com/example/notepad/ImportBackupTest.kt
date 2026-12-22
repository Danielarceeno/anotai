package com.example.notepad

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.BackupHelper
import com.example.notepad.data.Note
import com.example.notepad.data.NoteRepository
import com.example.notepad.data.drive.DriveBackupHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Importing a JSON backup used to insert every note unconditionally, duplicating whatever was
 *  already there. BackupImportTest covers the matching rules; this runs them against a real
 *  database, real JSON and a Drive sync. */
@RunWith(AndroidJUnit4::class)
class ImportBackupTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var repository: NoteRepository

    @Before
    fun setUp() {
        TestPrereqs.resetAppState()
        val db = AppDatabase.getInstance(context)
        repository = NoteRepository(db.noteDao(), context, db.noteTombstoneDao())
    }

    private fun import(json: String): List<Note> = runBlocking { repository.importNotes(BackupHelper.fromJson(json)!!) }
    private fun active(): List<Note> = runBlocking { repository.getAllForExport() }

    @Test
    fun importingTheSameFileTwice_keepsOneRowPerNote() {
        val json = BackupHelper.toJson(listOf(Note(title = "A", body = "a"), Note(title = "B", body = "b")))

        assertEquals(2, import(json).size)
        assertEquals("nothing new the second time", 0, import(json).size)
        assertEquals(listOf("A", "B"), active().map { it.title }.sorted())
    }

    @Test
    fun importingAFileWithoutUuidsTwice_keepsOneRowPerNote() {
        val json = """[{"title":"Old","body":"b","modifiedDate":100},{"title":"Old","body":"b","modifiedDate":100}]"""

        assertEquals(2, import(json).size)
        assertEquals(0, import(json).size)
        assertEquals(2, active().size)
    }

    @Test
    fun importingANewerCopy_updatesTheSameRow() {
        val id = runBlocking { repository.insert(Note(title = "Old title", body = "", modifiedDate = 100L)) }
        val newer = active().single().copy(title = "New title", modifiedDate = 200L)

        assertEquals(listOf(id), import(BackupHelper.toJson(listOf(newer))).map { it.id })
        assertEquals("New title", active().single().title)
    }

    @Test
    fun importingATrashedNote_bringsItBackAndTheNextSyncKeepsIt() {
        val id = runBlocking { repository.insert(Note(title = "Back please", body = "", modifiedDate = 100L)) }
        val json = BackupHelper.toJson(active())
        runBlocking { repository.delete(id) }
        val driveTombstones = runBlocking { repository.getTombstones() }

        import(json)

        assertEquals(id, active().single().id)
        assertTrue(runBlocking { repository.getTombstones() }.isEmpty())

        // Drive was synced while the note was deleted, so its copy still says "deleted".
        val drive = object : DriveBackupHelper.DriveRemoteStore {
            override suspend fun restore() = BackupHelper.BackupData(emptyList(), driveTombstones)
            override suspend fun backup(notes: List<Note>, tombstones: Map<String, Long>) = Unit
        }
        runBlocking { DriveBackupHelper.syncNow(context, repository, remoteStore = drive) }
        assertEquals(id, active().single().id)
    }
}
