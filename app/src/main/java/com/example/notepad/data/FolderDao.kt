package com.example.notepad.data

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update

@Dao
interface FolderDao {

    @Insert
    suspend fun insert(folder: Folder): Long

    @Update
    suspend fun update(folder: Folder)

    /** Other devices only take a note's folder name along with a newer note (backups know folders
     *  just by name), so its notes have to look newer too -- but by the smallest step there is, not
     *  [NoteEdits.stamped]'s "now". Nobody edited them: an edit made on another device and not
     *  synced yet must still win over this copy, and the list, sorted by date, must not reshuffle.
     *  [BackupRefs.folderRenames] recognizes that step. Trashed notes aren't synced. */
    @Query("UPDATE notes SET modifiedDate = modifiedDate + 1 WHERE folderId = :folderId AND activeState = ${Note.ACTIVE}")
    suspend fun touchNotes(folderId: Long)

    @Transaction
    suspend fun rename(folder: Folder, newName: String) {
        update(folder.copy(name = newName))
        touchNotes(folder.id)
    }

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM folders ORDER BY name ASC")
    fun observeAll(): LiveData<List<Folder>>

    @Query("SELECT * FROM folders ORDER BY name ASC")
    suspend fun getAll(): List<Folder>
}
