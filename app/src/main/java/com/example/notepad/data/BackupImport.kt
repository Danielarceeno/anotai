package com.example.notepad.data

import java.util.UUID

/** Matches a manually imported JSON backup against what's already on this device, so importing
 *  the same file twice (or over existing notes) doesn't duplicate anything. Pure logic;
 *  [NoteRepository.importNotes] applies the result. */
object BackupImport {

    /** A row to write: `note.id == 0` means insert, anything else updates that existing row. */
    data class Change(val note: Note, val clearTombstone: Boolean)

    /**
     * [existing] is every local row, trashed ones included; [tombstones] is uuid -> deletedAt.
     * Imported notes already here and at least as new are left out of the result.
     *
     * - No local row: insert.
     * - Active local row: the newer [Note.modifiedDate] wins, keeping the local row id.
     * - Trashed, or deleted for good (only its tombstone is left): importing is an explicit
     *   request to have the note back, so it returns to the active list with the newer of the
     *   two contents. Its modifiedDate moves past the deletion, because clearing the local
     *   tombstone isn't enough: the Drive backup carries its own copy of it, and the next merge
     *   would trash the note again.
     */
    fun plan(imported: List<Note>, existing: List<Note>, tombstones: Map<String, Long>, now: Long): List<Change> {
        // Should be one row per uuid, but imports made before this check existed left duplicates.
        val byUuid = existing.groupBy { it.uuid }.mapValues { (_, rows) ->
            rows.sortedWith(compareBy<Note> { it.activeState }.thenByDescending { it.modifiedDate }).first()
        }
        val importedUuids = imported.mapTo(mutableSetOf()) { it.uuid }
        // Rows a uuid-less note may be recognized as; each can be claimed only once.
        val unclaimed = existing.filterTo(mutableListOf()) { it.uuid !in importedUuids }

        return imported
            .map { note ->
                if (note.uuid in byUuid || !isLegacyUuid(note.uuid)) return@map note
                val same = unclaimed.firstOrNull {
                    it.modifiedDate == note.modifiedDate && it.title == note.title && it.body == note.body
                } ?: return@map note
                unclaimed.remove(same)
                note.copy(uuid = same.uuid)
            }
            .groupBy { it.uuid }
            .mapNotNull { (uuid, copies) ->
                val note = copies.maxByOrNull { it.modifiedDate }!!
                val local = byUuid[uuid]
                val deletedAt = tombstones[uuid]
                when {
                    local != null && local.activeState == Note.ACTIVE ->
                        if (note.modifiedDate > local.modifiedDate) Change(note.copy(id = local.id), false) else null
                    local != null || deletedAt != null -> {
                        val newest = if (local != null && local.modifiedDate >= note.modifiedDate) local else note
                        Change(
                            newest.copy(
                                id = local?.id ?: 0L,
                                activeState = Note.ACTIVE,
                                modifiedDate = maxOf(now, newest.modifiedDate, (deletedAt ?: 0L) + 1)
                            ),
                            clearTombstone = true
                        )
                    }
                    else -> Change(note.copy(id = 0L), false)
                }
            }
    }

    /** Uuid for a note from a backup older than [Note.uuid]. Derived from the note's own JSON and
     *  its position in the file rather than random, so reading the same file again gives the same
     *  uuid, while two identical notes in one file stay two notes. */
    fun legacyUuid(json: String, index: Int): String = UUID.nameUUIDFromBytes("$index:$json".toByteArray()).toString()

    /** Name-based uuids are version 3; [UUID.randomUUID], used for every other note, is version 4. */
    private fun isLegacyUuid(uuid: String): Boolean =
        try { UUID.fromString(uuid).version() == 3 } catch (e: IllegalArgumentException) { false }
}
