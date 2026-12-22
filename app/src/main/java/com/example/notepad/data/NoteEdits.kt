package com.example.notepad.data

/** Decides what a user edit to an existing note should write -- see [NoteRepository.edit]. */
object NoteEdits {

    /**
     * [after] with [Note.modifiedDate] bumped so the edit wins the next Drive merge (newer
     * modifiedDate wins, see [com.example.notepad.data.drive.DriveBackupHelper.mergeByUuid]), or
     * null if nothing actually changed: bumping a no-op would make this device's untouched copy
     * look newer than a real edit made on another one. Always strictly newer than [before], even
     * if that came from a device whose clock runs ahead of this one's.
     */
    fun stamped(before: Note, after: Note, now: Long): Note? =
        if (after == before) null else after.copy(modifiedDate = maxOf(now, before.modifiedDate + 1))

    /** [note] with its completion as it is in [stored], the current row (null if it's gone). */
    fun withCompletionOf(note: Note, stored: Note?): Note =
        if (stored == null) note else note.copy(completed = stored.completed, completedDates = stored.completedDates)
}
