package com.example.notepad.data

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.sqlite.db.SimpleSQLiteQuery
import com.example.notepad.widget.TodayNotesWidgetProvider
import java.io.File
import java.util.TimeZone
import kotlinx.coroutines.flow.Flow

/**
 * [appContext] should always be an application context (not an Activity one):
 * it's only used to refresh the home-screen widget after a mutation, so every
 * caller that changes a note gets that refresh for free instead of having to
 * remember to call [TodayNotesWidgetProvider.notifyNotesChanged] itself.
 */
class NoteRepository(
    private val dao: NoteDao,
    private val appContext: Context,
    private val tombstoneDao: NoteTombstoneDao
) {

    fun observeAll(): LiveData<List<Note>> = dao.observeAll()

    /**
     * Pages the main notes list from Room instead of loading every active note into memory at
     * once. [sortMode] matches [com.example.notepad.ui.NotesSortPrefs]'s `SORT_*` constants
     * (duplicated here as plain ints rather than a compile-time dependency, since those live in
     * the `ui` package and this is `data`); pinned notes always sort first, same as
     * [com.example.notepad.ui.NotesSortPrefs.apply] does for the non-paged lists.
     */
    fun observeAllPaged(filter: NoteFilter, sortMode: Int): Flow<PagingData<Note>> {
        val orderBy = when (sortMode) {
            1 -> "pinned DESC, colorIndex ASC" // SORT_COLOR
            2 -> "pinned DESC, title COLLATE NOCASE ASC" // SORT_TITLE
            3 -> "pinned DESC, CASE WHEN dueDate = 0 THEN 1 ELSE 0 END ASC, dueDate ASC" // SORT_DUE_DATE
            else -> "pinned DESC, modifiedDate DESC" // SORT_RECENT
        }
        val sql = "SELECT * FROM notes WHERE ${filter.whereClause()} ORDER BY $orderBy"
        return Pager(PagingConfig(pageSize = 30, enablePlaceholders = false)) {
            dao.observeAllPagedRaw(SimpleSQLiteQuery(sql))
        }.flow
    }

    suspend fun insert(note: Note): Long {
        val id = dao.insert(note)
        RemindersCache.invalidate()
        TodayNotesWidgetProvider.notifyNotesChanged(appContext)
        return id
    }

    suspend fun update(note: Note) {
        dao.update(note)
        RemindersCache.invalidate()
        TodayNotesWidgetProvider.notifyNotesChanged(appContext)
    }

    /** Applies a user's edit to the row as it is now (not to a possibly stale copy held by the
     *  screen), bumping [Note.modifiedDate] so it reaches other devices. [update] deliberately
     *  doesn't bump: the Drive sync writes through it and must keep the dates it merged. */
    suspend fun edit(id: Long, change: (Note) -> Note) {
        val current = dao.getById(id) ?: return
        NoteEdits.stamped(current, change(current), System.currentTimeMillis())?.let { update(it) }
    }

    /** [update] for the editor, which has no "done" control and may have loaded the note before it
     *  was marked done from the notification: saving must not undo that. */
    suspend fun updateKeepingCompletion(note: Note) {
        update(NoteEdits.withCompletionOf(note, dao.getById(note.id)))
    }

    /** Imports a manual backup without duplicating notes already here -- see
     *  [BackupImport.plan]. Returns the notes actually added, updated or brought back. */
    suspend fun importNotes(notes: List<Note>): List<Note> {
        val existing = dao.getAllForExport() + dao.getTrashedForCleanup()
        val saved = BackupImport.plan(notes, existing, getTombstones(), System.currentTimeMillis()).map { change ->
            val note = change.note
            val row = if (note.id == 0L) note.copy(id = dao.insert(note)) else note.also { dao.update(it) }
            if (change.clearTombstone) tombstoneDao.delete(note.uuid)
            row
        }
        if (saved.isNotEmpty()) {
            RemindersCache.invalidate()
            TodayNotesWidgetProvider.notifyNotesChanged(appContext)
        }
        return saved
    }

    /** Also records a tombstone for this note's uuid -- see [NoteTombstone]'s doc -- so a
     *  Drive backup merge doesn't resurrect it: [getAllForExport] (the merge's "local" side)
     *  only returns active notes, so without a tombstone a just-trashed note's uuid looks
     *  exactly like a brand new note only Drive has. */
    suspend fun delete(id: Long) {
        val note = dao.getById(id)
        dao.delete(id)
        if (note != null) {
            tombstoneDao.insert(NoteTombstone(note.uuid, deletionDate(note.modifiedDate, System.currentTimeMillis())))
        }
        RemindersCache.invalidate()
        TodayNotesWidgetProvider.notifyNotesChanged(appContext)
    }

    /** Clears the tombstone (if any) too: an explicit restore means the user wants this note
     *  back, so it should sync normally again instead of the next Drive merge treating it as
     *  still-deleted. Clearing it here isn't enough once it has been uploaded, since Drive (and
     *  every other device) hands it back -- see [restoredModifiedDate]. */
    suspend fun restore(id: Long) {
        val note = dao.getById(id) ?: return
        val deletedAt = getTombstones()[note.uuid]
        dao.restore(id, restoredModifiedDate(note.modifiedDate, deletedAt, System.currentTimeMillis()))
        tombstoneDao.delete(note.uuid)
        RemindersCache.invalidate()
        TodayNotesWidgetProvider.notifyNotesChanged(appContext)
    }

    /** uuid -> when it was deleted, for [com.example.notepad.data.drive.DriveBackupHelper
     *  .mergeByUuid] to tell "locally deleted on purpose" apart from "a genuinely new note only
     *  the remote backup has". */
    suspend fun getTombstones(): Map<String, Long> =
        tombstoneDao.getAll().associate { it.uuid to it.deletedAt }

    suspend fun getDeletedAt(uuid: String): Long? = tombstoneDao.getDeletedAt(uuid)

    /** Unions this device's own tombstones with a remote backup's (the newer [NoteTombstone
     *  .deletedAt] wins per uuid), persists the result locally, and returns it for
     *  [com.example.notepad.data.drive.DriveBackupHelper.mergeByUuid] to use. Without persisting
     *  a remote-only tombstone here, this device would forget about it the moment it's no longer
     *  included in whichever other device's backup it first saw it in -- it needs to keep
     *  rejecting that uuid on every future merge, not just this one. */
    suspend fun mergeTombstones(remote: Map<String, Long>): Map<String, Long> {
        val local = getTombstones()
        val merged = unionTombstones(local, remote)
        // Only the ones that are actually new or newer than what's already stored: this runs on
        // every sync, and the tombstone table only ever grows, so rewriting every row each time
        // was one redundant write transaction per tombstone, forever.
        merged.forEach { (uuid, deletedAt) ->
            if (local[uuid] != deletedAt) tombstoneDao.insert(NoteTombstone(uuid, deletedAt))
        }
        return merged
    }

    /** Trashes a note without stamping a fresh tombstone over it, for when a Drive merge (see
     *  [com.example.notepad.data.drive.DriveBackupHelper.mergeByUuid]) already determined --
     *  using a tombstone [mergeTombstones] already persisted -- that this note was deleted on
     *  another device. [delete] would otherwise record "deleted just now" here, clobbering the
     *  real cross-device deletion time that other devices still need to compare against. */
    suspend fun trashLocally(id: Long) {
        dao.delete(id)
        RemindersCache.invalidate()
        TodayNotesWidgetProvider.notifyNotesChanged(appContext)
    }

    suspend fun deleteForever(id: Long) {
        deleteImageFile(dao.getById(id))
        dao.deleteForever(id)
        RemindersCache.invalidate()
    }

    suspend fun emptyTrash() {
        dao.getTrashedForCleanup()
            .filter { it.imagePath.isNotBlank() }
            .forEach { File(it.imagePath).delete() }
        dao.emptyTrash()
    }

    private fun deleteImageFile(note: Note?) {
        if (note != null && note.imagePath.isNotBlank()) File(note.imagePath).delete()
    }

    fun observeTrashed(): LiveData<List<Note>> = dao.observeTrashed()

    /** Every active note's id in the given scope ([folderId] of 0 meaning "every folder"), for
     *  "select all" -- independent of how much of a paged list has actually loaded on screen. */
    suspend fun getAllIds(filter: NoteFilter): List<Long> =
        dao.getIdsRaw(SimpleSQLiteQuery("SELECT id FROM notes WHERE ${filter.whereClause()}"))

    suspend fun getAllForExport(): List<Note> = dao.getAllForExport()

    suspend fun getById(id: Long): Note? = dao.getById(id)

    suspend fun getByUuid(uuid: String): Note? = dao.getByUuid(uuid)

    /** Moves every note's days from one time zone to another -- see [NoteZone]. Not an edit, so
     *  [Note.modifiedDate] stays: bumping it would beat real edits made on other devices. */
    suspend fun moveDays(from: TimeZone, to: TimeZone): Boolean {
        var changed = false
        for (note in dao.getAllDated()) {
            val moved = NoteZone.moved(note, from, to)
            if (moved == note) continue
            dao.replaceDays(
                note.id, moved.dueDate, moved.repeatUntil, moved.completedDates,
                note.dueDate, note.repeatUntil, note.completedDates
            )
            changed = true
        }
        if (changed) {
            RemindersCache.invalidate()
            TodayNotesWidgetProvider.notifyNotesChanged(appContext)
        }
        return changed
    }

    fun observeAllReminders(): LiveData<List<Note>> = dao.observeAllReminders()

    /** Short-TTL memoized -- see [RemindersCache]'s doc for why: this specific query gets hit by
     *  more than one independent consumer within milliseconds of the same note mutation. */
    suspend fun getAllReminders(): List<Note> = RemindersCache.get { dao.getAllReminders() }

    /**
     * [query] is the raw text the user typed; this builds the LIKE pattern and escapes '%', '_'
     * and '\' so a user searching for an actual percent sign or underscore doesn't get treated
     * as a wildcard -- same as before the search moved onto the `notes_fts` trigram index (see
     * [NoteDao.search]'s doc): that index just makes the same substring scan faster, it doesn't
     * change what matches.
     */
    fun search(query: String): LiveData<List<Note>> {
        val pattern = "%${escapeLikePattern(query)}%"
        val sql = """
            SELECT notes.* FROM notes
            JOIN notes_fts ON notes.id = notes_fts.rowid
            WHERE notes.activeState = ${Note.ACTIVE}
            AND (notes_fts.title LIKE ? ESCAPE '\' OR notes_fts.body LIKE ? ESCAPE '\')
            ORDER BY notes.modifiedDate DESC
        """.trimIndent()
        return dao.search(SimpleSQLiteQuery(sql, arrayOf(pattern, pattern)))
    }

    companion object {
        /** When a note counts as deleted: never before its own last edit, which can lie ahead of
         *  [now] if it was made on a device whose clock runs ahead. The copy still in Drive would
         *  otherwise look like an edit made after the deletion, and the note would come back. */
        fun deletionDate(modifiedDate: Long, now: Long): Long = maxOf(now, modifiedDate)

        fun unionTombstones(local: Map<String, Long>, remote: Map<String, Long>): Map<String, Long> =
            (local.keys + remote.keys).associateWith { uuid -> maxOf(local[uuid] ?: 0L, remote[uuid] ?: 0L) }

        /** A restored note's new [Note.modifiedDate]: strictly after its deletion, which is what
         *  makes it win over copies of the tombstone. Not simply [now], because [deletedAt] may
         *  come from a device whose clock is ahead, or be this very millisecond (a quick undo). */
        fun restoredModifiedDate(modifiedDate: Long, deletedAt: Long?, now: Long): Long =
            maxOf(now, modifiedDate, (deletedAt ?: 0L) + 1)

        fun escapeLikePattern(raw: String): String =
            raw.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_")
    }
}
