package com.example.notepad

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.ui.NoteFormatting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The keyboard underlines the word being typed with a real [UnderlineSpan], told apart from the
 *  user's own underline only by [Spanned.SPAN_COMPOSING]. */
@RunWith(AndroidJUnit4::class)
class NoteFormattingComposingTest {

    private fun save(vararg spans: Triple<Any, IntRange, Int>): Pair<String, Boolean> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var saved: Pair<String, Boolean>
        instrumentation.runOnMainSync {
            val text = SpannableStringBuilder("buy milk")
            spans.forEach { (span, range, flags) -> text.setSpan(span, range.first, range.last + 1, flags) }
            saved = NoteFormatting.save(EditText(instrumentation.targetContext).apply { setText(text) })
        }
        return saved
    }

    private val composing = Triple<Any, IntRange, Int>(
        UnderlineSpan(), 4..7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or Spanned.SPAN_COMPOSING
    )

    @Test
    fun theKeyboardsUnderline_isNotSavedAsFormatting() {
        assertEquals("buy milk" to false, save(composing))
    }

    @Test
    fun besideRealFormatting_onlyTheKeyboardsUnderlineIsDropped() {
        val (body, isFormatted) = save(Triple(StyleSpan(Typeface.BOLD), 0..2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE), composing)
        assertTrue(isFormatted && body.contains("<b>buy</b>"))
        assertFalse(body.contains("<u>"))
    }

    @Test
    fun theUsersOwnUnderline_isKept() {
        val (body, isFormatted) = save(Triple(UnderlineSpan(), 4..7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE))
        assertTrue(isFormatted && body.contains("<u>milk</u>"))
    }
}
