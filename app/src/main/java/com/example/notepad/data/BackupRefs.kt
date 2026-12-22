package com.example.notepad.data

import java.io.File
import java.io.IOException
import java.io.OutputStream

/** A note's folder and photo as a backup describes them: by name, never by [Note.folderId] or
 *  [Note.imagePath], which only mean something on the device that wrote them. "" is an explicit
 *  "none"; null means the backup doesn't say, because an older app version wrote it. */
data class PortableRefs(val folderName: String?, val photoName: String?)

/**
 * Translates [PortableRefs] to this device's own ids and paths. A stored photo is never modified
 * in place (picking another one creates a new file), so its uuid + file name identifies its
 * contents: every device keeps the name, and a photo already here is never fetched or written
 * again.
 */
object BackupRefs {
    private val SAFE_NAME = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]*")

    fun photoName(imagePath: String): String = File(imagePath).name

    /** Where a photo received for note [uuid] is stored, or null if either part isn't a plain
     *  file name -- they come from a file anyone could have edited, and must not be able to point
     *  outside [imagesDir]. */
    fun photoFile(imagesDir: File, uuid: String, photoName: String): File? =
        if (SAFE_NAME.matches(uuid) && SAFE_NAME.matches(photoName)) File(File(imagesDir, uuid), photoName) else null

    /** The [Note.imagePath] a received note should have here. [existing] is this device's current
     *  row for it, if any: its photo is kept when it's the same one, or when the backup doesn't
     *  say. The returned file may not exist yet; the path still records which photo the note is
     *  meant to have, so a later sync can fetch it. */
    fun imagePath(photoName: String?, uuid: String, existing: Note?, imagesDir: File): String {
        val current = existing?.imagePath.orEmpty()
        return when {
            photoName == null -> current
            photoName.isEmpty() -> ""
            photoName(current) == photoName && File(current).exists() -> current
            else -> photoFile(imagesDir, uuid, photoName)?.path ?: current
        }
    }

    /** The local folder id for a received note, or null if a folder called [folderName] has to be
     *  created first. */
    fun folderId(folderName: String?, existing: Note?, folders: List<Folder>): Long? = when {
        folderName == null -> existing?.folderId ?: 0L
        folderName.isBlank() -> 0L
        else -> folders.firstOrNull { it.name == folderName }?.id
    }

    /** [here]: this device's folders (by id) that another device renamed, and to what. [there]: old
     *  name -> new name of folders renamed on this device that the backup doesn't know of yet. */
    data class FolderRenames(val here: Map<Long, String>, val there: Map<String, String>)

    /** A rename moves its notes' dates by 1 ms ([FolderDao.rename]), which a real edit practically
     *  never does. This leaves room for a few renames between two syncs. */
    private const val MAX_RENAME_STEP = 100L

    /**
     * Tells a renamed folder apart from notes that were moved to another one, by comparing the two
     * copies of the same note. Without this the notes would still arrive under the new name, but
     * the old folder would stay behind, empty or holding whatever was edited in the meantime.
     */
    fun folderRenames(
        local: List<Note>,
        remote: List<Note>,
        refs: Map<String, PortableRefs>,
        folders: List<Folder>
    ): FolderRenames {
        val here = mutableMapOf<Long, String>()
        val there = mutableMapOf<String, String>()
        val names = folders.mapTo(mutableSetOf()) { it.name }
        val foldersById = folders.associateBy { it.id }
        val localByUuid = local.associateBy { it.uuid }
        for (remoteNote in remote) {
            val localNote = localByUuid[remoteNote.uuid] ?: continue
            val folder = foldersById[localNote.folderId] ?: continue
            val remoteName = refs[remoteNote.uuid]?.folderName
            if (remoteName.isNullOrBlank() || remoteName == folder.name || remoteName in names) continue
            when (remoteNote.modifiedDate - localNote.modifiedDate) {
                in 1..MAX_RENAME_STEP ->
                    if (folder.id !in here && remoteName !in here.values) here[folder.id] = remoteName
                in -MAX_RENAME_STEP..-1 -> if (remoteName !in there) there[remoteName] = folder.name
            }
        }
        return FolderRenames(here, there)
    }

    /** Writes through a temporary file, so [dest] either exists complete or not at all. */
    fun writePhoto(dest: File, write: (OutputStream) -> Unit) {
        dest.parentFile?.mkdirs()
        val temp = File(dest.path + ".tmp")
        try {
            temp.outputStream().use(write)
            if (!temp.renameTo(dest)) throw IOException("Could not move the photo into place")
        } finally {
            temp.delete()
        }
    }
}
