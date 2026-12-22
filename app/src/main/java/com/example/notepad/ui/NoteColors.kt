package com.example.notepad.ui

import android.content.Context
import com.example.notepad.R
import com.example.notepad.data.Note

/** Shared palette used by both the note list cards and the color picker in the editor. */
object NoteColors {
    val values = intArrayOf(
        R.color.note_color_0,
        R.color.note_color_1,
        R.color.note_color_2,
        R.color.note_color_3,
        R.color.note_color_4,
        R.color.note_color_5,
        R.color.note_color_6,
        R.color.note_color_7
    )

    fun colorResFor(colorIndex: Int): Int = values[colorIndex.coerceIn(0, values.lastIndex)]

    /** The actual color to render for [note]: its free custom RGB pick if it has one, otherwise
     *  its [Note.colorIndex] into the fixed palette above. */
    fun resolveArgb(context: Context, note: Note): Int =
        note.customColorArgb ?: context.getColor(colorResFor(note.colorIndex))

    /** True when [colorInt] is light enough that it needs dark text/icons on top of it. */
    fun isLight(colorInt: Int): Boolean {
        val r = android.graphics.Color.red(colorInt)
        val g = android.graphics.Color.green(colorInt)
        val b = android.graphics.Color.blue(colorInt)
        val luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        return luminance > 0.6
    }

    /** [noteColor] for a small mark (bar, dot, circle) on the screen's own background: pulled
     *  toward the text color, or a black note's mark would vanish on the dark theme. */
    fun accentFor(context: Context, noteColor: Int): Int =
        blend(noteColor, context.getColor(R.color.on_surface), 0.35f)

    /** The editor's screen color: [surface] with [ratio] of the note's color. The default black
     *  and the grays leave the theme's own color alone. */
    fun screenTint(surface: Int, noteColor: Int, ratio: Float): Int =
        if (isGray(noteColor)) surface else blend(surface, noteColor, ratio)

    /** A note card's background: the theme's [surface] with a hint of the note's own color, light
     *  enough that the theme's normal text colors stay readable on any color. */
    fun cardTint(surface: Int, noteColor: Int): Int = blend(surface, noteColor, if (isGray(noteColor)) 0.06f else 0.17f)

    fun cardStroke(surface: Int, noteColor: Int): Int = blend(surface, noteColor, if (isGray(noteColor)) 0.2f else 0.38f)

    /** Black is the default note color: at full strength it would turn most of the list gray. */
    private fun isGray(color: Int): Boolean {
        val channels = listOf(color shr 16 and 0xFF, color shr 8 and 0xFF, color and 0xFF)
        return channels.max() - channels.min() < 16
    }

    /** Opaque mix of [from] and [to], [ratio] being [to]'s share. */
    fun blend(from: Int, to: Int, ratio: Float): Int {
        fun channel(shift: Int): Int {
            val a = from shr shift and 0xFF
            val b = to shr shift and 0xFF
            return Math.round(a + (b - a) * ratio) shl shift
        }
        return (0xFF shl 24) or channel(16) or channel(8) or channel(0)
    }
}
