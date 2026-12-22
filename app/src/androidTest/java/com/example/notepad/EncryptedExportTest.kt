package com.example.notepad

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.BackupHelper
import com.example.notepad.data.Folder
import com.example.notepad.data.Note
import com.example.notepad.data.NoteRepository
import com.example.notepad.security.EncryptedFile
import com.example.notepad.security.PasswordHasher
import com.example.notepad.security.PasswordHasher.toHex
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** [BackupHelper.export]/[BackupHelper.import] with a password, on the device's own crypto. The
 *  format itself is covered by `EncryptedFileTest`. */
@RunWith(AndroidJUnit4::class)
class EncryptedExportTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.cacheDir, "encrypted-test.anotai")
    private val photoBytes = ByteArray(200_000) { (it * 31).toByte() } // several chunks
    private lateinit var db: AppDatabase
    private lateinit var repository: NoteRepository

    @Before
    fun setUp() {
        TestPrereqs.resetAppState()
        db = AppDatabase.getInstance(context)
        repository = NoteRepository(db.noteDao(), context, db.noteTombstoneDao())
        BackupHelper.imagesDir(context).deleteRecursively()
        file.delete()
    }

    @After
    fun tearDown() {
        file.delete()
        BackupHelper.imagesDir(context).deleteRecursively()
    }

    private fun export(password: String?, vararg notes: Note) =
        runBlocking { BackupHelper.export(context, Uri.fromFile(file), notes.toList(), password) }

    private fun import(password: String?) = runBlocking { BackupHelper.import(context, Uri.fromFile(file), password) }

    /** Exports a locked note with a folder and a photo, then leaves the device empty. */
    private fun exportOneAndWipe() {
        val folderId = runBlocking { db.folderDao().insert(Folder(name = "Trips")) }
        val photo = File(BackupHelper.imagesDir(context).apply { mkdirs() }, "img_1.jpg").apply { writeBytes(photoBytes) }
        export(PASSWORD, Note(title = "Locked", body = "bank code", passwordHash = "h", passwordSalt = "s", folderId = folderId, imagePath = photo.path))
        db.clearAllTables()
        BackupHelper.imagesDir(context).deleteRecursively()
    }

    private fun assertNothingChanged() = runBlocking {
        assertTrue(db.folderDao().getAll().isEmpty())
        assertTrue(repository.getAllForExport().isEmpty())
        assertFalse(BackupHelper.imagesDir(context).walk().any { it.isFile })
    }

    @Test
    fun withTheRightPassword_theNoteItsFolderAndItsPhotoComeBack() {
        exportOneAndWipe()
        val bytes = file.readBytes().toString(Charsets.ISO_8859_1)
        for (readable in listOf("bank code", "Locked", "Trips")) assertFalse(bytes.contains(readable))

        val note = import(PASSWORD)!!.single()

        assertEquals("bank code", note.body)
        assertEquals("h", note.passwordHash)
        assertEquals("Trips", runBlocking { db.folderDao().getAll() }.single { it.id == note.folderId }.name)
        assertArrayEquals(photoBytes, File(note.imagePath).readBytes())
    }

    @Test
    fun withAWrongOrMissingPassword_nothingChanges() {
        exportOneAndWipe()
        for (password in listOf(null, "", "wrong password")) {
            assertThrows(EncryptedFile.WrongPasswordException::class.java) { import(password) }
        }
        assertNothingChanged()
    }

    @Test
    fun aDamagedOrCutOffFile_isRejected_andLeavesNothingBehind() {
        exportOneAndWipe()
        val intact = file.readBytes()

        file.writeBytes(intact.copyOf(intact.size - 1))
        assertNull(import(PASSWORD))
        file.writeBytes(intact.clone().also { it[it.size - 1]++ })
        assertNull(import(PASSWORD))

        assertNothingChanged()
    }

    @Test
    fun withoutAPassword_theFileIsStillPlainJson_andReplacesALongerFileCompletely() {
        file.writeText("x".repeat(5000))
        export(null, Note(title = "Plain", body = "b"))

        assertTrue(file.readText().startsWith("[") && file.readText().endsWith("]"))
        assertEquals("Plain", import(null)!!.single().title)
    }

    /** The two ways of deriving the key (see [PasswordHasher.pbkdf2]) must agree on this device's
     *  crypto provider too, or a file made on Android 7 wouldn't open here. */
    @Test
    fun bothKeyDerivationsAgreeOnThisDevice() {
        val salt = ByteArray(16) { it.toByte() }
        assertEquals(
            PasswordHasher.pbkdf2("coração 123", salt, 1000).toHex(),
            PasswordHasher.pbkdf2WithMac("coração 123", salt, 1000).toHex()
        )
        // Tapping "Unlock" with nothing typed: just wrong, not a crash.
        assertFalse(PasswordHasher.matches("", salt, "00"))
    }

    private companion object {
        const val PASSWORD = "correct horse"
    }
}
