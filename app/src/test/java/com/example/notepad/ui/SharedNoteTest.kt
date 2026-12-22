package com.example.notepad.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedNoteTest {

    @Test
    fun `subject becomes the title and text the body`() {
        assertEquals(SharedNote("A page", "https://example.com"), SharedNote.parse("A page", "https://example.com"))
        assertEquals(SharedNote("", "just text"), SharedNote.parse(null, "just text"))
        assertEquals(SharedNote("only a subject", ""), SharedNote.parse("only a subject", null))
    }

    @Test
    fun `nothing to save gives no note`() {
        assertNull(SharedNote.parse(null, null))
        assertNull(SharedNote.parse(" \n", "\t\r\n \u0000"))
    }

    @Test
    fun `markup and checklist marks stay as typed`() {
        val text = "<b>bold</b> &amp; [x] done"
        assertEquals(text, SharedNote.parse(null, text)!!.body)
    }

    @Test
    fun `the title is one line, the body keeps its lines, control characters go`() {
        val note = SharedNote.parse("two\r\nlines", "a\r\nb\rc\td\u0000\u001B")!!
        assertEquals("two lines", note.title)
        assertEquals("a\nb\nc\td", note.body)
    }

    @Test
    fun `too much text is shortened, and says so`() {
        val note = SharedNote.parse("t".repeat(5_000), "b".repeat(SharedNote.MAX_BODY_LENGTH + 1))!!
        assertEquals(SharedNote.MAX_TITLE_LENGTH, note.title.length)
        assertEquals(SharedNote.MAX_BODY_LENGTH, note.body.length)
        assertTrue(note.truncated)
        assertFalse(SharedNote.parse(null, "b".repeat(SharedNote.MAX_BODY_LENGTH))!!.truncated)
    }

    @Test
    fun `shortening never cuts an emoji in half`() {
        assertEquals("ab", "ab\uD83D\uDE00".takeWhole(3))
        assertEquals("ab\uD83D\uDE00", "ab\uD83D\uDE00".takeWhole(4))
    }
}
