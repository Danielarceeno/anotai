package com.example.notepad.data

/** What the notes list is narrowed to. [folderId] 0 means "every folder". The list itself and
 *  "select all" both go through [whereClause], so a bulk delete can never reach a note the
 *  current filter is hiding. */
data class NoteFilter(val folderId: Long = 0L, val kind: Kind = Kind.ALL) {

    enum class Kind { ALL, CHECKLISTS, DATED }

    fun whereClause(): String = buildString {
        append("activeState = ${Note.ACTIVE}")
        if (folderId != 0L) append(" AND folderId = $folderId")
        when (kind) {
            Kind.ALL -> Unit
            Kind.CHECKLISTS -> append(" AND type = ${Note.TYPE_CHECKLIST}")
            Kind.DATED -> append(" AND dueDate != 0")
        }
    }
}
