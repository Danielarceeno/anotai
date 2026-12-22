package com.example.notepad.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Base64OutputStream
import android.util.JsonReader
import android.util.JsonToken
import com.example.notepad.security.EncryptedFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Plain-JSON export/import of every active note, for manual backups and Google Drive sync
 *  (see [com.example.notepad.data.drive.DriveBackupHelper]) -- no sync server involved either way.
 *
 *  "folderName" and "imageName" are what a receiving device goes by (see [PortableRefs]).
 *  "folderId" and "imagePath" are still written for older app versions, which know nothing else.
 *  Photo contents are embedded ("imageData") only in the manual export; Drive keeps them as
 *  separate files, so its JSON -- read and rewritten whole on every sync -- stays small. */
object BackupHelper {

    /** [folderNames] maps this device's folder ids to names. */
    fun toJson(notes: List<Note>, folderNames: Map<Long, String> = emptyMap()): String =
        toJsonArray(notes, folderNames).toString(2)

    private fun toJsonArray(notes: List<Note>, folderNames: Map<Long, String>): JSONArray {
        val array = JSONArray()
        notes.forEach { array.put(noteToJson(it, folderNames)) }
        return array
    }

    private fun noteToJson(note: Note, folderNames: Map<Long, String>): JSONObject =
                JSONObject().apply {
                    put("title", note.title)
                    put("body", note.body)
                    put("isFormatted", note.isFormatted)
                    put("folderId", note.folderId)
                    put("colorIndex", note.colorIndex)
                    put("type", note.type)
                    put("dueDate", note.dueDate)
                    put("repetition", note.repetition)
                    put("repeatUntil", note.repeatUntil)
                    put("reminderTimeMinutes", note.reminderTimeMinutes)
                    put("reminderEndTimeMinutes", note.reminderEndTimeMinutes)
                    put("completed", note.completed)
                    put("completedDates", note.completedDates)
                    // Which zone's midnights the days above are (see [NoteZone]).
                    put("timeZone", TimeZone.getDefault().id)
                    put("pinned", note.pinned)
                    put("imagePath", note.imagePath)
                    put("modifiedDate", note.modifiedDate)
                    put("uuid", note.uuid)
                    put("passwordHash", note.passwordHash)
                    put("passwordSalt", note.passwordSalt)
                    put("customColorArgb", note.customColorArgb ?: JSONObject.NULL)
                    // Left out (= "doesn't say") if the id matches no folder here.
                    val folderName = if (note.folderId == 0L) "" else folderNames[note.folderId]
                    if (folderName != null) put("folderName", folderName)
                    put("imageName", BackupRefs.photoName(note.imagePath))
                }

    /** Returns null if [text] isn't JSON this function could have produced. The notes come back
     *  with no folder or photo: those need [localize]. */
    fun fromJson(text: String): List<Note>? = parseNotes(text)?.map { it.first }

    private fun parseNotes(text: String): List<Pair<Note, PortableRefs>>? = try {
        val array = JSONArray(text)
        (0 until array.length()).map { i ->
            val obj = array.getJSONObject(i)
            noteFromJson(obj, i) to refsFromJson(obj)
        }
    } catch (e: Exception) {
        null
    }

    private fun refsFromJson(obj: JSONObject) = PortableRefs(
        folderName = if (obj.has("folderName")) obj.getString("folderName") else null,
        // An older version's imagePath still names the photo, even though its directory is
        // meaningless here. Blank says nothing: those versions blank it when the file is missing.
        photoName = if (obj.has("imageName")) obj.getString("imageName")
            else BackupRefs.photoName(obj.optString("imagePath", "")).ifEmpty { null }
    )

    /** [i] is the note's position in the file (see [BackupImport.legacyUuid]). */
    private fun noteFromJson(obj: JSONObject, i: Int): Note =
            Note(
                title = obj.getString("title"),
                body = obj.getString("body"),
                isFormatted = obj.optBoolean("isFormatted", false),
                colorIndex = obj.optInt("colorIndex", 0),
                type = obj.optInt("type", Note.TYPE_TEXT),
                dueDate = obj.optLong("dueDate", 0L),
                repetition = obj.optInt("repetition", Note.REPEAT_NONE),
                repeatUntil = obj.optLong("repeatUntil", 0L),
                reminderTimeMinutes = obj.optInt("reminderTimeMinutes", -1),
                reminderEndTimeMinutes = obj.optInt("reminderEndTimeMinutes", -1),
                completed = obj.optBoolean("completed", false),
                completedDates = obj.optString("completedDates", ""),
                pinned = obj.optBoolean("pinned", false),
                modifiedDate = obj.optLong("modifiedDate", System.currentTimeMillis()),
                // Older backups (pre-merge support) won't have a uuid; give each such note its
                // own rather than leaving it blank, so it merges as "new" instead of every
                // pre-upgrade note colliding on the same empty-string uuid. Repeatable, not
                // random, so importing the same old file again recognizes its own notes.
                uuid = obj.optString("uuid").ifBlank { BackupImport.legacyUuid(obj.toString(), i) },
                passwordHash = obj.optString("passwordHash", ""),
                passwordSalt = obj.optString("passwordSalt", ""),
                customColorArgb = if (obj.isNull("customColorArgb")) null else obj.optInt("customColorArgb")
            ).let { note ->
                val zone = obj.optString("timeZone", "") // older backups don't say
                if (zone.isEmpty()) note else NoteZone.moved(note, TimeZone.getTimeZone(zone), TimeZone.getDefault())
            }

    /** [refs] is keyed by [Note.uuid]. */
    data class BackupData(
        val notes: List<Note>,
        val tombstones: Map<String, Long>,
        val refs: Map<String, PortableRefs> = emptyMap()
    )

    fun imagesDir(context: Context): File = File(context.filesDir, "images")

    private val folderMutex = Mutex()

    /** Gives a note received from a backup this device's own folder id (creating the folder if
     *  there's none by that name) and photo path. [existing] is the row it's about to replace. */
    suspend fun localize(context: Context, note: Note, refs: PortableRefs?, existing: Note?): Note =
        withContext(Dispatchers.IO) {
            val folderName = refs?.folderName
            val folderDao = AppDatabase.getInstance(context).folderDao()
            // Locked so a sync and an import running together don't both create the same folder.
            val folderId = folderMutex.withLock {
                BackupRefs.folderId(folderName, existing, folderDao.getAll())
                    ?: folderDao.insert(Folder(name = folderName.orEmpty()))
            }
            note.copy(
                folderId = folderId,
                imagePath = BackupRefs.imagePath(refs?.photoName, note.uuid, existing, imagesDir(context))
            )
        }

    /** Applies folder renames made on another device, and returns [remote]'s refs with the ones made
     *  on this device applied -- see [BackupRefs.folderRenames]. To be called before [localize]. */
    suspend fun matchRenamedFolders(context: Context, local: List<Note>, remote: BackupData): Map<String, PortableRefs> =
        withContext(Dispatchers.IO) {
            val folderDao = AppDatabase.getInstance(context).folderDao()
            folderMutex.withLock {
                val folders = folderDao.getAll()
                val renames = BackupRefs.folderRenames(local, remote.notes, remote.refs, folders)
                // Not FolderDao.rename: the notes' dates already come from the other device.
                folders.forEach { folder -> renames.here[folder.id]?.let { folderDao.update(folder.copy(name = it)) } }
                remote.refs.mapValues { (_, refs) -> refs.copy(folderName = renames.there[refs.folderName] ?: refs.folderName) }
            }
        }

    /** Same note fields as [toJson], plus each device's deletion tombstones (uuid ->
     *  [NoteTombstone.deletedAt]) -- used only for the Google Drive backup file (see
     *  [com.example.notepad.data.drive.DriveBackupHelper]), so a note deleted on one device can
     *  be recognized as deleted by another device that still has it locally and never synced
     *  while the deletion happened (see [NoteTombstone]'s doc for why a local-only tombstone
     *  wasn't enough for that case). Local manual export/import still use the plain array
     *  [toJson]/[fromJson] above. */
    fun toJsonWithTombstones(
        notes: List<Note>,
        tombstones: Map<String, Long>,
        folderNames: Map<Long, String> = emptyMap()
    ): String {
        val tombstoneArray = JSONArray()
        tombstones.forEach { (uuid, deletedAt) ->
            tombstoneArray.put(JSONObject().apply { put("uuid", uuid); put("deletedAt", deletedAt) })
        }
        return JSONObject().apply {
            put("notes", toJsonArray(notes, folderNames))
            put("tombstones", tombstoneArray)
        }.toString(2)
    }

    /** Returns null if [text] isn't JSON this function (or legacy [toJson]) could have produced.
     *  A Drive backup file written before tombstone syncing was added is still a plain notes
     *  array -- parsed fine here too, just with no tombstones. */
    fun fromJsonWithTombstones(text: String): BackupData? {
        return try {
            if (text.trimStart().startsWith("[")) {
                parseNotes(text)?.let { backupData(it, emptyMap()) }
            } else {
                val obj = JSONObject(text)
                val notes = parseNotes(obj.getJSONArray("notes").toString()) ?: return null
                val tombstones = mutableMapOf<String, Long>()
                val tombstoneArray = obj.optJSONArray("tombstones")
                if (tombstoneArray != null) {
                    for (i in 0 until tombstoneArray.length()) {
                        val t = tombstoneArray.getJSONObject(i)
                        tombstones[t.getString("uuid")] = t.getLong("deletedAt")
                    }
                }
                backupData(notes, tombstones)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun backupData(parsed: List<Pair<Note, PortableRefs>>, tombstones: Map<String, Long>) =
        BackupData(parsed.map { it.first }, tombstones, parsed.associate { (note, refs) -> note.uuid to refs })

    /** Same format as [toJson] plus each photo's contents, written straight to the file one note
     *  at a time: all of them together as one string could exhaust the app's memory. With a
     *  [password], the file is encrypted (see [EncryptedFile]); without one, anyone can read it. */
    suspend fun export(context: Context, uri: Uri, notes: List<Note>, password: String? = null) = withContext(Dispatchers.IO) {
        val folderNames = AppDatabase.getInstance(context).folderDao().getAll().associate { it.id to it.name }
        // "t": some providers otherwise keep the end of a longer file this one replaces.
        val file = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open the file")
        file.use { stream ->
            val out = if (password == null) stream.buffered() else EncryptedFile.encrypt(stream.buffered(), password)
            fun write(text: String) = out.write(text.toByteArray())
            write("[")
            notes.forEachIndexed { i, note ->
                write(if (i == 0) "\n" else ",\n")
                val json = noteToJson(note, folderNames).toString()
                val photo = File(note.imagePath)
                if (note.imagePath.isNotBlank() && photo.isFile) {
                    // Reopens the object to append one more field; base64 needs no JSON escaping.
                    write(json.dropLast(1) + ",\"imageData\":\"")
                    Base64OutputStream(out, Base64.NO_WRAP or Base64.NO_CLOSE).use { encoder ->
                        photo.inputStream().use { it.copyTo(encoder) }
                    }
                    write("\"}")
                } else {
                    write(json)
                }
            }
            write("\n]")
            out.close()
        }
    }

    /** Returns null if [uri] isn't a file [export] (any version of it) or the Drive backup could
     *  have produced, or if it's damaged. The returned notes are ready to store: folders exist and
     *  photos are already on disk.
     *  @throws EncryptedFile.WrongPasswordException if the file is encrypted and [password] is
     *  missing or doesn't open it. Nothing has been changed then either. */
    suspend fun import(context: Context, uri: Uri, password: String? = null): List<Note>? = withContext(Dispatchers.IO) {
        val noteDao = AppDatabase.getInstance(context).noteDao()
        val writtenPhotos = mutableListOf<File>()
        try {
            val parsed = mutableListOf<Pair<Note, PortableRefs>>()
            val file = context.contentResolver.openInputStream(uri) ?: return@withContext null
            file.use {
                val content = decrypted(file.buffered(), password)
                val reader = JsonReader(content.bufferedReader())
                for ((i, obj) in noteObjects(reader).withIndex()) {
                    val note = noteFromJson(obj, i)
                    val refs = refsFromJson(obj)
                    parsed.add(note to refs)
                    val imageData = obj.optString("imageData", "")
                    val photoName = refs.photoName
                    if (imageData.isEmpty() || photoName == null) continue
                    val existing = noteDao.getByUuid(note.uuid)
                    if (isSuperseded(note, existing)) continue
                    val dest = BackupRefs.photoFile(imagesDir(context), note.uuid, photoName) ?: continue
                    val path = BackupRefs.imagePath(photoName, note.uuid, existing, imagesDir(context))
                    if (path == dest.path && !dest.exists()) {
                        BackupRefs.writePhoto(dest) { it.write(Base64.decode(imageData, Base64.DEFAULT)) }
                        writtenPhotos.add(dest)
                    }
                }
                // An encrypted file is only known to be complete once read to its very end.
                val rest = ByteArray(8192)
                while (content.read(rest) != -1) Unit
            }
            // Only once the whole file has proved readable, so a bad one leaves no folders behind.
            parsed.map { (note, refs) ->
                val existing = noteDao.getByUuid(note.uuid)
                if (existing != null && isSuperseded(note, existing)) {
                    note.copy(folderId = existing.folderId, imagePath = existing.imagePath)
                } else {
                    localize(context, note, refs, existing)
                }
            }
        } catch (e: Exception) {
            writtenPhotos.forEach { it.delete() }
            if (e is CancellationException || e is EncryptedFile.WrongPasswordException) throw e
            null
        }
    }

    private fun decrypted(input: InputStream, password: String?): InputStream = when {
        !EncryptedFile.isEncrypted(input) -> input
        password.isNullOrEmpty() -> throw EncryptedFile.WrongPasswordException()
        else -> EncryptedFile.decrypt(input, password)
    }

    /** This device already has the same or a newer version of [note], so its folder and photo
     *  must not leave anything new behind. */
    private fun isSuperseded(note: Note, existing: Note?) =
        existing != null && existing.modifiedDate >= note.modifiedDate

    /** Reads one note at a time, so only one photo is ever in memory. Accepts the plain array and
     *  the Drive format's object with a "notes" array. */
    private fun noteObjects(reader: JsonReader): Sequence<JSONObject> = sequence {
        reader.isLenient = true // like JSONArray's own parser
        if (reader.peek() == JsonToken.BEGIN_OBJECT) {
            reader.beginObject()
            while (reader.nextName() != "notes") reader.skipValue() // throws if there is none
        }
        reader.beginArray()
        while (reader.hasNext()) {
            val obj = JSONObject()
            reader.beginObject()
            while (reader.hasNext()) {
                val name = reader.nextName()
                when (reader.peek()) {
                    JsonToken.BOOLEAN -> obj.put(name, reader.nextBoolean())
                    // Numbers too: JSONObject's getters convert from strings.
                    JsonToken.STRING, JsonToken.NUMBER -> obj.put(name, reader.nextString())
                    JsonToken.NULL -> { reader.nextNull(); obj.put(name, JSONObject.NULL) }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            yield(obj)
        }
        reader.endArray()
    }
}
