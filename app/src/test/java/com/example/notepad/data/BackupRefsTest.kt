package com.example.notepad.data

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** How a note received from a backup is matched to this device's own folders and photos. */
class BackupRefsTest {

    @get:Rule
    val temp = TemporaryFolder()
    private lateinit var images: File

    @Before
    fun setUp() {
        images = temp.newFolder("images")
    }

    private fun existing(folderId: Long = 0L, imagePath: String = "") =
        Note(id = 1, title = "t", body = "", folderId = folderId, imagePath = imagePath, uuid = "u")

    @Test
    fun `a folder is matched by name, whatever its id here`() {
        val folders = listOf(Folder(id = 3, name = "Work"), Folder(id = 7, name = "Home"))
        assertEquals(7L, BackupRefs.folderId("Home", null, folders))
    }

    @Test
    fun `a folder this device doesn't have must be created, not guessed`() {
        assertNull(BackupRefs.folderId("Trips", existing(folderId = 3), listOf(Folder(id = 3, name = "Work"))))
    }

    @Test
    fun `an explicit no-folder moves the note out of its folder`() {
        assertEquals(0L, BackupRefs.folderId("", existing(folderId = 3), emptyList()))
    }

    @Test
    fun `a backup that doesn't name the folder leaves the local one alone`() {
        assertEquals(3L, BackupRefs.folderId(null, existing(folderId = 3), emptyList()))
        assertEquals(0L, BackupRefs.folderId(null, null, listOf(Folder(id = 3, name = "Work"))))
    }

    @Test
    fun `a photo already on this device keeps its own file`() {
        val file = File(images, "img_1.jpg").apply { writeText("jpeg") }
        assertEquals(file.path, BackupRefs.imagePath("img_1.jpg", "u", existing(imagePath = file.path), images))
    }

    @Test
    fun `a new photo gets a path of this device's own`() {
        val expected = File(File(images, "u"), "img_2.jpg").path
        assertEquals(expected, BackupRefs.imagePath("img_2.jpg", "u", null, images))
        // Same name, but the recorded file isn't here (another device's path).
        val foreign = existing(imagePath = "/data/user/0/elsewhere/img_2.jpg")
        assertEquals(expected, BackupRefs.imagePath("img_2.jpg", "u", foreign, images))
    }

    @Test
    fun `a backup that doesn't mention a photo never drops the local one`() {
        assertEquals("/x/img_1.jpg", BackupRefs.imagePath(null, "u", existing(imagePath = "/x/img_1.jpg"), images))
        assertEquals("", BackupRefs.imagePath("", "u", existing(imagePath = "/x/img_1.jpg"), images))
    }

    @Test
    fun `names that could escape the images directory are refused`() {
        for (bad in listOf("..", "../../databases/notepad.db", "a/b.jpg", "", ".hidden")) {
            assertNull(bad, BackupRefs.photoFile(images, "u", bad))
            assertNull(bad, BackupRefs.photoFile(images, bad, "img.jpg"))
        }
    }

    @Test
    fun `a photo that fails halfway leaves no file behind`() {
        val dest = File(File(images, "u"), "img.jpg")
        try {
            BackupRefs.writePhoto(dest) { it.write(1); throw IOException("connection lost") }
        } catch (e: IOException) {
            // expected
        }
        assertFalse(dest.exists())
        assertTrue(dest.parentFile!!.listFiles()!!.isEmpty())

        BackupRefs.writePhoto(dest) { it.write(byteArrayOf(1, 2)) }
        assertEquals(2L, dest.length())
    }
}
