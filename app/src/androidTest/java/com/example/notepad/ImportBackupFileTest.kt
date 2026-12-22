package com.example.notepad

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.BackupHelper
import com.example.notepad.data.Folder
import com.example.notepad.data.Note
import com.example.notepad.data.NoteRepository
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The whole manual-import path Settings uses: [BackupHelper.import] (folders, photos) followed by
 *  [NoteRepository.importNotes] (matching by uuid). Each half has its own tests; this covers the
 *  two together, on a real file. */
@RunWith(AndroidJUnit4::class)
class ImportBackupFileTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.cacheDir, "import-test.json")
    private val photo = File(context.filesDir, "images/import-test.jpg")
    private val photoBytes = byteArrayOf(1, 2, 3, 4, 5)
    private lateinit var db: AppDatabase
    private lateinit var repository: NoteRepository

    @Before
    fun setUp() {
        TestPrereqs.resetAppState()
        openDatabase()
        photo.parentFile!!.mkdirs()
        photo.writeBytes(photoBytes)
    }

    @After
    fun cleanUp() {
        file.delete()
        photo.delete()
    }

    private fun openDatabase() {
        db = AppDatabase.getInstance(context)
        repository = NoteRepository(db.noteDao(), context, db.noteTombstoneDao())
    }

    private fun import(): List<Note> = runBlocking {
        repository.importNotes(BackupHelper.import(context, Uri.fromFile(file))!!)
    }

    private fun active(): List<Note> = runBlocking { repository.getAllForExport() }

    /** Exports one note with a folder and a photo. */
    private fun exportOne() = runBlocking {
        val folderId = db.folderDao().insert(Folder(name = "Work"))
        repository.insert(Note(title = "Filed", body = "", folderId = folderId, imagePath = photo.path, modifiedDate = 100L))
        BackupHelper.export(context, Uri.fromFile(file), active())
    }

    @Test
    fun importingTheSameFileTwice_onAnotherDevice_addsOneNoteOneFolderAndItsPhoto() {
        exportOne()
        // "Another device": empty database, and a photo that isn't there.
        TestPrereqs.resetAppState()
        openDatabase()
        photo.delete()
        // Takes an id, so the folder's id from the file is wrong here.
        runBlocking { db.folderDao().insert(Folder(name = "Unrelated")) }

        assertEquals(1, import().size)
        assertEquals("nothing new the second time", 0, import().size)

        val note = active().single()
        val folders = runBlocking { db.folderDao().getAll() }
        assertEquals(listOf("Unrelated", "Work"), folders.map { it.name }.sorted())
        assertEquals("Work", folders.single { it.id == note.folderId }.name)
        assertArrayEquals(photoBytes, File(note.imagePath).readBytes())
    }

    @Test
    fun importingOverATrashedNote_bringsItBackWithItsFolderAndPhoto() {
        exportOne()
        val before = active().single()
        runBlocking { repository.delete(before.id) }

        assertEquals(1, import().size)

        val after = active().single()
        assertEquals(before.id, after.id)
        assertEquals(before.folderId, after.folderId)
        assertArrayEquals(photoBytes, File(after.imagePath).readBytes())
    }

    @Test
    fun importingAFileWithoutUuidsTwice_keepsOneRowPerNote() {
        file.writeText("""[{"title":"Old","body":"b","modifiedDate":100},{"title":"Old","body":"b","modifiedDate":100}]""")

        assertEquals(2, import().size)
        assertEquals(0, import().size)
        assertEquals(2, active().size)
    }
}
