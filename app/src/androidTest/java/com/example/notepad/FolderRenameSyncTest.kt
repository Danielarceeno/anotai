package com.example.notepad

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.BackupHelper
import com.example.notepad.data.Folder
import com.example.notepad.data.FolderRepository
import com.example.notepad.data.Note
import com.example.notepad.data.NoteRepository
import com.example.notepad.data.PortableRefs
import com.example.notepad.data.drive.DriveBackupHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Regression guard for "a renamed folder only reached other devices once one of its notes was
 *  edited". The matching rules themselves are covered on the JVM by `FolderRenamesTest`. */
@RunWith(AndroidJUnit4::class)
class FolderRenameSyncTest {

    private lateinit var context: Context
    private lateinit var notes: NoteRepository
    private lateinit var folders: FolderRepository

    private class FakeStore(private val remote: BackupHelper.BackupData) : DriveBackupHelper.DriveRemoteStore {
        override suspend fun restore() = remote
        override suspend fun backup(notes: List<Note>, tombstones: Map<String, Long>) = Unit
    }

    @Before
    fun setUp() {
        TestPrereqs.resetAppState()
        context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = AppDatabase.getInstance(context)
        notes = NoteRepository(db.noteDao(), context, db.noteTombstoneDao())
        folders = FolderRepository(db.folderDao(), db.noteDao())
    }

    private fun sync(vararg remote: Pair<Note, String>) = runBlocking {
        val refs = remote.associate { (note, folder) -> note.uuid to PortableRefs(folder, null) }
        val data = BackupHelper.BackupData(remote.map { it.first.copy(id = 0, folderId = 0) }, emptyMap(), refs)
        DriveBackupHelper.syncNow(context, notes, remoteStore = FakeStore(data))
    }

    @Test
    fun renaming_makesOnlyItsActiveNotesNewer_byTheSmallestStep() = runBlocking {
        val id = folders.insert("Work")
        val filed = notes.insert(Note(title = "Filed", body = "", folderId = id, modifiedDate = 100L, passwordHash = "h"))
        val other = notes.insert(Note(title = "Other", body = "", modifiedDate = 100L))
        val trashed = notes.insert(Note(title = "Trashed", body = "", folderId = id, modifiedDate = 100L))
        notes.delete(trashed)

        folders.rename(Folder(id, "Work"), "Work") // unchanged
        assertEquals(100L, notes.getById(filed)?.modifiedDate)
        folders.rename(Folder(id, "Work"), "Job")

        assertEquals(101L, notes.getById(filed)?.modifiedDate)
        assertEquals("h", notes.getById(filed)?.passwordHash)
        assertEquals(100L, notes.getById(other)?.modifiedDate)
        assertEquals(100L, notes.getById(trashed)?.modifiedDate)
    }

    @Test
    fun aRenameFromAnotherDevice_renamesTheFolderInPlace_andKeepsANewerLocalEdit() = runBlocking {
        val id = folders.insert("Work")
        val a = notes.getById(notes.insert(Note(title = "A", body = "", folderId = id, modifiedDate = 100L)))!!
        val b = notes.getById(notes.insert(Note(title = "B edited here", body = "", folderId = id, modifiedDate = 90_000L)))!!

        sync(a.copy(modifiedDate = 101L) to "Job", b.copy(title = "B", modifiedDate = 101L) to "Job")

        assertEquals(listOf(Folder(id, "Job")), folders.getAll())
        assertEquals(id, notes.getById(a.id)?.folderId)
        assertEquals("B edited here", notes.getById(b.id)?.title)
        assertEquals(id, notes.getById(b.id)?.folderId)
    }

    @Test
    fun anEditFromAnotherDevice_winsOverARenameHere_withoutBringingTheOldFolderBack() = runBlocking {
        val id = folders.insert("Work")
        val a = notes.getById(notes.insert(Note(title = "A", body = "", folderId = id, modifiedDate = 100L)))!!
        val b = notes.getById(notes.insert(Note(title = "B", body = "", folderId = id, modifiedDate = 100L)))!!
        folders.rename(Folder(id, "Work"), "Job")

        sync(a to "Work", b.copy(title = "B edited there", modifiedDate = 90_000L) to "Work")

        assertEquals(listOf(Folder(id, "Job")), folders.getAll())
        assertEquals("B edited there", notes.getById(b.id)?.title)
        assertEquals(id, notes.getById(b.id)?.folderId)
    }
}
