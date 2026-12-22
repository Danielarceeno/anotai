package com.example.notepad.data.drive

import com.example.notepad.data.BackupRefs
import com.example.notepad.data.Folder
import com.example.notepad.data.Note
import com.example.notepad.data.NoteEdits
import com.example.notepad.data.NoteRepository
import com.example.notepad.data.PortableRefs
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Two devices taking turns syncing through one Drive, step by step as a user would. Every decision
 * is the app's own ([DriveBackupHelper.mergeByUuid], [DriveBackupHelper.resolveBeforeWrite],
 * [NoteEdits], [BackupRefs], [NoteRepository]'s dates); only the storage around it -- database,
 * Drive, network -- is replaced by the small in-memory [Device] and [Cloud] below, which follow
 * [DriveBackupHelper.syncNow]'s steps. The real one runs in DriveSyncNowIntegrationTest.
 */
class TwoDeviceSyncTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class Cloud {
        var notes: List<Pair<Note, PortableRefs>>? = null
        var tombstones = emptyMap<String, Long>()
        val photos = mutableMapOf<String, ByteArray>()
    }

    /** [clockOffset]: how far this device's clock is from the real time. */
    private inner class Device(name: String, var clockOffset: Long = 0) {
        val imagesDir: File = temp.newFolder(name)
        val rows = mutableMapOf<Long, Note>()
        val folders = mutableListOf<Folder>()
        var tombstones = mapOf<String, Long>()
        private var lastId = if (name == "a") 0L else 100L // ids mean nothing to the other device

        private val now get() = time + clockOffset
        val active get() = rows.values.filter { it.activeState == Note.ACTIVE }
        val titles get() = active.map { it.title }.sorted()

        fun add(title: String, folderId: Long = 0, imagePath: String = ""): Note {
            val note = Note(++lastId, title, "", folderId, imagePath = imagePath, modifiedDate = now)
            rows[note.id] = note
            return note
        }

        fun find(uuid: String) = rows.values.single { it.uuid == uuid }

        fun edit(uuid: String, change: (Note) -> Note) {
            val note = find(uuid)
            NoteEdits.stamped(note, change(note), now)?.let { rows[it.id] = it }
        }

        fun delete(uuid: String) {
            val note = find(uuid)
            rows[note.id] = note.copy(activeState = Note.TRASHED)
            tombstones = tombstones + (uuid to NoteRepository.deletionDate(note.modifiedDate, now))
        }

        fun restore(uuid: String) {
            val note = find(uuid)
            val date = NoteRepository.restoredModifiedDate(note.modifiedDate, tombstones[uuid], now)
            rows[note.id] = note.copy(activeState = Note.ACTIVE, modifiedDate = date)
            tombstones = tombstones - uuid
        }

        fun emptyTrash() {
            rows.values.filter { it.activeState == Note.TRASHED }.forEach { rows.remove(it.id) }
        }

        fun folder(name: String): Long = Folder(++lastId, name).also { folders.add(it) }.id

        fun folderOf(note: Note) = folders.firstOrNull { it.id == note.folderId }?.name

        /** [duringDownload] is what the user does here while the sync waits for the network. */
        fun sync(cloud: Cloud, duringDownload: () -> Unit = {}) {
            val local = active
            val remote = cloud.notes
            val remoteTombstones = cloud.tombstones
            duringDownload()
            val merged = if (remote == null) local else {
                tombstones = NoteRepository.unionTombstones(tombstones, remoteTombstones)
                val result = DriveBackupHelper.mergeByUuid(local, remote.map { it.first }, tombstones)
                apply(local, result, remote.associate { it.first.uuid to it.second })
            }
            cloud.notes = merged.map {
                it.copy(folderId = 0, imagePath = "") to
                    PortableRefs(folderOf(it).orEmpty(), BackupRefs.photoName(it.imagePath))
            }
            cloud.tombstones = tombstones
            val inUse = merged.filter { it.imagePath.isNotEmpty() }.associateBy { photoKey(it) }
            for ((key, note) in inUse) {
                val file = File(note.imagePath)
                if (key !in cloud.photos && file.isFile) cloud.photos[key] = file.readBytes()
            }
            cloud.photos.keys.retainAll(inUse.keys)
            for ((key, note) in inUse) {
                val bytes = cloud.photos[key] ?: continue
                if (!File(note.imagePath).exists()) BackupRefs.writePhoto(File(note.imagePath)) { it.write(bytes) }
            }
        }

        private fun photoKey(note: Note) = note.uuid + "-" + BackupRefs.photoName(note.imagePath)

        private fun apply(local: List<Note>, result: DriveBackupHelper.MergeResult, refs: Map<String, PortableRefs>): List<Note> {
            val applied = result.notes.mapNotNull { note ->
                if (note.id != 0L && note in local) return@mapNotNull note
                val existing = rows[note.id] ?: rows.values.firstOrNull { it.uuid == note.uuid }
                val resolved = DriveBackupHelper.resolveBeforeWrite(note, existing, tombstones[note.uuid])
                if (resolved !== note) return@mapNotNull resolved
                val ref = refs.getValue(note.uuid)
                val folderId = BackupRefs.folderId(ref.folderName, existing, folders) ?: folder(ref.folderName!!)
                note.copy(
                    id = existing?.id ?: ++lastId,
                    folderId = folderId,
                    imagePath = BackupRefs.imagePath(ref.photoName, note.uuid, existing, imagesDir)
                ).also { rows[it.id] = it }
            }
            for (id in result.locallyDeletedIds) {
                val note = rows.getValue(id)
                if (DriveBackupHelper.isDeleted(note, tombstones[note.uuid])) rows[id] = note.copy(activeState = Note.TRASHED)
            }
            return applied
        }
    }

    private var time = 1_000_000L
    private val cloud = Cloud()
    private lateinit var a: Device
    private lateinit var b: Device

    @Before
    fun setUp() {
        a = Device("a")
        b = Device("b")
    }

    private fun later() { time += 60_000 }

    /** A note both devices already have. */
    private fun shared(title: String = "Note", imagePath: String = ""): String {
        val uuid = a.add(title, imagePath = imagePath).uuid
        syncBoth()
        later()
        return uuid
    }

    /** Twice each, so that what one uploads last also reaches the other. */
    private fun syncBoth() = repeat(2) {
        a.sync(cloud)
        b.sync(cloud)
    }

    private fun assertBothHave(vararg titles: String) {
        assertEquals("device a", titles.sorted(), a.titles)
        assertEquals("device b", titles.sorted(), b.titles)
    }

    @Test
    fun `notes written on each device end up on both`() {
        a.add("From A")
        b.add("From B")
        syncBoth()
        assertBothHave("From A", "From B")
    }

    @Test
    fun `edited on both - the later edit wins, whoever syncs first`() {
        for (firstToSync in listOf("a", "b")) {
            val uuid = shared("Both $firstToSync")
            a.edit(uuid) { it.copy(title = "$firstToSync: earlier") }
            later()
            b.edit(uuid) { it.copy(title = "$firstToSync: later") }
            (if (firstToSync == "a") a else b).sync(cloud)
            syncBoth()
            assertEquals("$firstToSync: later", a.find(uuid).title)
            assertEquals("$firstToSync: later", b.find(uuid).title)
        }
    }

    @Test
    fun `deleted on one device - it goes to the trash on the other and stays there`() {
        val uuid = shared()
        a.delete(uuid)
        syncBoth()
        assertBothHave()
        a.emptyTrash()
        syncBoth()
        assertBothHave()
    }

    @Test
    fun `deleted on one, edited later on the other - the edit wins, as the same row`() {
        val uuid = shared()
        val rowOnA = a.find(uuid).id
        a.delete(uuid)
        a.sync(cloud)
        later()
        b.edit(uuid) { it.copy(title = "Still needed") }
        syncBoth()
        assertBothHave("Still needed")
        assertEquals(rowOnA, a.active.single().id)
    }

    @Test
    fun `edited on one, deleted later on the other - it stays deleted`() {
        val uuid = shared()
        a.edit(uuid) { it.copy(title = "Edited") }
        a.sync(cloud)
        later()
        b.delete(uuid) // without having seen the edit
        syncBoth()
        assertBothHave()
    }

    @Test
    fun `restored after both devices had deleted it`() {
        val uuid = shared()
        a.delete(uuid)
        syncBoth()
        later()
        b.restore(uuid)
        syncBoth()
        assertBothHave("Note")
        later()
        a.delete(uuid)
        syncBoth()
        assertBothHave()
    }

    /** The other device's clock runs an hour ahead, so its notes are dated in the future here.
     *  Deleting one used to be undone by the next sync. */
    @Test
    fun `a note from a device whose clock is ahead can be deleted`() {
        b.clockOffset = 3_600_000
        val uuid = b.add("From the future").uuid
        syncBoth()
        later()
        a.delete(uuid)
        syncBoth()
        assertBothHave()
    }

    @Test
    fun `a note from a device whose clock is ahead can be edited and restored`() {
        b.clockOffset = 3_600_000
        val uuid = b.add("From the future").uuid
        syncBoth()
        later()
        a.edit(uuid) { it.copy(title = "Edited on A") }
        syncBoth()
        assertBothHave("Edited on A")
        b.delete(uuid)
        syncBoth()
        a.restore(uuid)
        syncBoth()
        assertBothHave("Edited on A")
    }

    /** A sync can wait seconds for the network, and used to write its result over whatever the
     *  user had done to the note in that time. */
    @Test
    fun `an edit made while a sync is downloading isn't overwritten by it`() {
        val uuid = shared()
        b.edit(uuid) { it.copy(title = "From B") }
        b.sync(cloud)
        later()
        a.sync(cloud) { a.edit(uuid) { it.copy(title = "Typed during the sync") } }
        assertEquals(listOf("Typed during the sync"), a.titles)
        syncBoth()
        assertBothHave("Typed during the sync")
    }

    @Test
    fun `a deletion made while a sync is downloading isn't undone by it`() {
        val uuid = shared()
        b.edit(uuid) { it.copy(title = "From B") }
        b.sync(cloud)
        later()
        a.sync(cloud) { a.delete(uuid) }
        assertEquals(emptyList<String>(), a.titles)
        syncBoth()
        assertBothHave()
    }

    @Test
    fun `a note edited while a sync brings its older deletion is kept`() {
        val uuid = shared()
        b.delete(uuid)
        b.sync(cloud)
        later()
        a.sync(cloud) { a.edit(uuid) { it.copy(title = "Edited just now") } }
        assertEquals(listOf("Edited just now"), a.titles)
        syncBoth()
        assertBothHave("Edited just now")
    }

    @Test
    fun `a photo reaches the other device, also after deleting and restoring the note`() {
        val bytes = ByteArray(1000) { it.toByte() }
        val photo = File(a.imagesDir, "img_1.jpg").apply { writeBytes(bytes) }
        val uuid = shared("With photo", photo.path)
        assertArrayEquals(bytes, File(b.find(uuid).imagePath).readBytes())
        assertFalse("each device has its own file", b.find(uuid).imagePath == photo.path)

        a.delete(uuid)
        syncBoth()
        assertTrue("a deleted note's photo leaves Drive", cloud.photos.isEmpty())
        later()
        b.restore(uuid)
        syncBoth()
        assertEquals(photo.path, a.find(uuid).imagePath)
        assertArrayEquals(bytes, cloud.photos.values.single())
    }

    @Test
    fun `editing the text elsewhere keeps the photo, and removing the photo removes it on both`() {
        val photo = File(a.imagesDir, "img_1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val uuid = shared("With photo", photo.path)
        b.edit(uuid) { it.copy(title = "Edited") }
        syncBoth()
        assertEquals(photo.path, a.find(uuid).imagePath)
        later()
        a.edit(uuid) { it.copy(imagePath = "") }
        syncBoth()
        assertEquals("", b.find(uuid).imagePath)
        assertTrue(cloud.photos.isEmpty())
    }

    @Test
    fun `a note keeps its folder by name, and both devices share one folder of that name`() {
        b.folder("Unrelated")
        val uuid = a.add("Filed", a.folder("Work")).uuid
        val other = b.add("Also filed", b.folder("Work")).uuid
        syncBoth()
        assertEquals("Work", b.folderOf(b.find(uuid)))
        assertEquals("Work", a.folderOf(a.find(other)))
        assertEquals(listOf("Work"), a.folders.map { it.name })
        assertEquals(listOf("Unrelated", "Work"), b.folders.map { it.name })
        later()
        b.edit(uuid) { it.copy(folderId = 0) }
        syncBoth()
        assertEquals(null, a.folderOf(a.find(uuid)))
    }

    @Test
    fun `syncing again and again changes nothing`() {
        val photo = File(a.imagesDir, "img_1.jpg").apply { writeBytes(byteArrayOf(1)) }
        shared("Kept", photo.path)
        a.delete(shared("Deleted"))
        b.add("Filed", b.folder("Work"))
        syncBoth()
        val before = listOf(a.rows.toMap(), b.rows.toMap(), a.folders.toList(), b.folders.toList(), cloud.tombstones)
        repeat(3) {
            later()
            syncBoth()
        }
        assertEquals(before, listOf(a.rows.toMap(), b.rows.toMap(), a.folders.toList(), b.folders.toList(), cloud.tombstones))
    }
}
