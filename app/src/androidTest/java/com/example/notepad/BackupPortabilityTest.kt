package com.example.notepad

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.BackupHelper
import com.example.notepad.data.Folder
import com.example.notepad.data.Note
import com.example.notepad.data.NoteRepository
import com.example.notepad.data.drive.DriveBackupHelper
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A backup used to carry only the writing device's folder ids and photo paths, so on any other
 * device notes landed in the wrong folder and lost their photos. "Another device" is simulated by
 * wiping the database and the photos between writing a backup and reading it, and then giving the
 * folder id the backup mentions to an unrelated folder.
 */
@RunWith(AndroidJUnit4::class)
class BackupPortabilityTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: NoteRepository
    private lateinit var backupFile: File
    private val photoBytes = ByteArray(50_000) { (it * 31).toByte() }

    @Before
    fun setUp() {
        TestPrereqs.resetAppState()
        context = InstrumentationRegistry.getInstrumentation().targetContext
        db = AppDatabase.getInstance(context)
        repository = NoteRepository(db.noteDao(), context, db.noteTombstoneDao())
        backupFile = File(context.cacheDir, "portability-test.json")
        BackupHelper.imagesDir(context).deleteRecursively()
    }

    @After
    fun tearDown() {
        backupFile.delete()
        BackupHelper.imagesDir(context).deleteRecursively()
    }

    /** Passes everything through the real JSON, and keeps photos the way Drive does. */
    private inner class JsonStore : DriveBackupHelper.DriveRemoteStore {
        var json: String? = null
        val photos = mutableMapOf<String, ByteArray>()
        var fetches = 0

        override suspend fun restore() = json?.let { BackupHelper.fromJsonWithTombstones(it)!! }

        override suspend fun backup(notes: List<Note>, tombstones: Map<String, Long>) {
            json = BackupHelper.toJsonWithTombstones(notes, tombstones, folderNames())
            notes.map { File(it.imagePath) }.filter { it.isFile }.forEach { photos[it.name] = it.readBytes() }
        }

        override suspend fun fetchPhoto(uuid: String, photoName: String, dest: File): Boolean {
            fetches++
            val bytes = photos[photoName] ?: return false
            dest.parentFile!!.mkdirs()
            dest.writeBytes(bytes)
            return true
        }
    }

    private suspend fun folderNames() = db.folderDao().getAll().associate { it.id to it.name }

    private suspend fun folderNameOf(note: Note) = folderNames()[note.folderId]

    private suspend fun insertNoteWithFolderAndPhoto(): Note {
        val folderId = db.folderDao().insert(Folder(id = 42, name = "Trips"))
        val photo = File(BackupHelper.imagesDir(context).apply { mkdirs() }, "img_123.jpg")
        photo.writeBytes(photoBytes)
        val note = Note(title = "Portable", body = "b", folderId = folderId, imagePath = photo.path, modifiedDate = 1_000L)
        return note.copy(id = repository.insert(note))
    }

    private suspend fun becomeAnotherDevice() {
        db.clearAllTables()
        BackupHelper.imagesDir(context).deleteRecursively()
        db.folderDao().insert(Folder(id = 42, name = "Unrelated"))
    }

    private suspend fun sync(store: JsonStore) = DriveBackupHelper.syncNow(context, repository, remoteStore = store)

    private suspend fun export(notes: List<Note>) = BackupHelper.export(context, Uri.fromFile(backupFile), notes)

    private suspend fun import() = BackupHelper.import(context, Uri.fromFile(backupFile))

    @Test
    fun manualExport_bringsFolderAndPhotoToAnotherDevice() = runBlocking {
        val plain = Note(title = "No extras \"quoted\" ção", body = "x", customColorArgb = -123, modifiedDate = 1_700_000_000_123L)
        export(listOf(insertNoteWithFolderAndPhoto(), plain))
        becomeAnotherDevice()

        val imported = import()!!

        assertEquals("Trips", folderNameOf(imported[0]))
        assertArrayEquals(photoBytes, File(imported[0].imagePath).readBytes())
        assertEquals(plain.copy(id = 0), imported[1])
    }

    @Test
    fun importingOverTheSameNote_keepsItsOwnPhotoFileAndFolder() = runBlocking {
        val note = insertNoteWithFolderAndPhoto()
        export(listOf(note))

        val imported = import()!!.single()

        assertEquals(note.imagePath, imported.imagePath)
        assertEquals(note.folderId, imported.folderId)
        assertEquals(1, db.folderDao().getAll().size)
        assertEquals(1, BackupHelper.imagesDir(context).walk().count { it.isFile })
    }

    @Test
    fun olderBackups_stillImport_withoutTrustingTheirFolderIdOrPath() = runBlocking {
        becomeAnotherDevice()
        val note = """{"title":"Old","body":"b","folderId":42,"imagePath":"/data/user/0/other/img_9.jpg","uuid":"old-1"}"""
        for (json in listOf("[$note]", """{"notes":[$note],"tombstones":[{"uuid":"x","deletedAt":1}]}""")) {
            backupFile.writeText(json)
            val imported = import()!!.single()
            assertEquals("Old", imported.title)
            assertEquals(0L, imported.folderId)
            assertFalse(File(imported.imagePath).exists())
            assertTrue(imported.imagePath.startsWith(BackupHelper.imagesDir(context).path))
        }
    }

    @Test
    fun aTruncatedBackup_isRejectedAndLeavesNothingBehind() = runBlocking {
        export(listOf(insertNoteWithFolderAndPhoto(), Note(title = "Second", body = "")))
        becomeAnotherDevice()
        backupFile.writeText(backupFile.readText().dropLast(20))

        assertNull(import())

        assertEquals(listOf("Unrelated"), db.folderDao().getAll().map { it.name })
        assertEquals(0, BackupHelper.imagesDir(context).walk().count { it.isFile })
    }

    @Test
    fun driveSync_bringsFolderAndPhotoToAnotherDevice_once() = runBlocking {
        val store = JsonStore()
        insertNoteWithFolderAndPhoto()
        sync(store)
        assertFalse("photos must not be inside the synced JSON", store.json!!.contains("imageData"))
        becomeAnotherDevice()

        sync(store)

        val received = repository.getAllForExport().single()
        assertEquals("Trips", folderNameOf(received))
        assertArrayEquals(photoBytes, File(received.imagePath).readBytes())
        assertEquals(1_000L, received.modifiedDate)

        sync(store)
        assertEquals("an already-downloaded photo must not be fetched again", 1, store.fetches)
        assertEquals(received, repository.getAllForExport().single())
        assertEquals(2, db.folderDao().getAll().size)
    }

    @Test
    fun aPhotoThatCouldNotBeDownloaded_isFetchedByALaterSync() = runBlocking {
        val store = JsonStore()
        insertNoteWithFolderAndPhoto()
        sync(store)
        val uploaded = store.photos.toMap()
        store.photos.clear()
        becomeAnotherDevice()
        sync(store)
        assertFalse(File(repository.getAllForExport().single().imagePath).exists())

        store.photos.putAll(uploaded)
        sync(store)

        assertArrayEquals(photoBytes, File(repository.getAllForExport().single().imagePath).readBytes())
    }

    @Test
    fun anEditFromAnOlderAppVersion_keepsTheLocalFolderAndPhoto() = runBlocking {
        val note = insertNoteWithFolderAndPhoto()
        val store = JsonStore()
        store.json = """{"notes":[{"title":"Edited","body":"b","folderId":7,"imagePath":"",""" +
            """"modifiedDate":2000,"uuid":"${note.uuid}"}],"tombstones":[]}"""

        sync(store)

        val updated = repository.getById(note.id)!!
        assertEquals("Edited", updated.title)
        assertEquals(note.folderId, updated.folderId)
        assertEquals(note.imagePath, updated.imagePath)
        assertTrue(File(updated.imagePath).exists())
    }
}
