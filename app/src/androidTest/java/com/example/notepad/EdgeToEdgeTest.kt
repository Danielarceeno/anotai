package com.example.notepad

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.example.notepad.ui.CalendarActivity
import com.example.notepad.ui.LockActivity
import com.example.notepad.ui.MainActivity
import com.example.notepad.ui.NoteEditorActivity
import com.example.notepad.ui.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real screens given made-up system bar and keyboard sizes, so it doesn't matter which bars the
 *  device has. The rule itself is covered by EdgePaddingTest. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class EdgeToEdgeTest {

    private val statusBar = 80
    private val navigationBar = 48
    private val keyboard = 700

    @Before
    fun resetState() = TestPrereqs.resetAppState()

    private fun insets(keyboardHeight: Int) = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, statusBar, 0, navigationBar))
        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboardHeight))
        .build()

    private fun Activity.root(): View = findViewById<ViewGroup>(android.R.id.content).getChildAt(0)

    private fun Activity.show(keyboardHeight: Int = 0) {
        ViewCompat.dispatchApplyWindowInsets(root(), insets(keyboardHeight))
    }

    private inline fun <reified T : Activity> onScreen(crossinline check: (T) -> Unit) {
        ActivityScenario.launch(T::class.java).use { scenario -> scenario.onActivity { check(it) } }
    }

    @Test
    fun calendar_barsReachBehindTheSystemOnes() = onScreen<CalendarActivity> {
        it.show(keyboardHeight = 0)
        val toolbar = it.findViewById<View>(R.id.toolbar)
        val height = toolbar.layoutParams.height
        assertEquals(statusBar, toolbar.paddingTop)
        assertEquals(navigationBar, it.findViewById<View>(R.id.bottomNav).paddingBottom)
        assertEquals(0, it.root().paddingBottom)

        // Insets arrive many times; nothing may add up.
        it.show(keyboardHeight = 0)
        assertEquals(height, toolbar.layoutParams.height)
        assertEquals(statusBar, toolbar.paddingTop)
    }

    @Test
    fun settings_endsAboveTheNavigationBar() = onScreen<SettingsActivity> {
        it.show()
        assertEquals(navigationBar, it.root().paddingBottom)
    }

    @Test
    fun editor_toolsStayRightAboveTheKeyboard() = onScreen<NoteEditorActivity> {
        val tools = it.findViewById<View>(R.id.editorTools)
        val ownPadding = tools.paddingTop // the same 4dp as its bottom one
        it.show(keyboard)
        assertEquals(keyboard, it.root().paddingBottom)
        assertEquals(ownPadding, tools.paddingBottom)

        it.show()
        assertEquals(0, it.root().paddingBottom)
        assertEquals(ownPadding + navigationBar, tools.paddingBottom)
    }

    @Test
    fun lockScreen_keepsItsOwnMargins() = onScreen<LockActivity> {
        val margin = it.root().paddingLeft
        it.show(keyboard)
        assertEquals(margin + statusBar, it.root().paddingTop)
        assertEquals(margin + keyboard, it.root().paddingBottom)
    }

    /** An always-enabled "back" callback would turn off the system's preview of where back leads. */
    @Test
    fun back_isLeftToTheSystemWhenTheresNothingToIntercept() {
        onScreen<MainActivity> { assertFalse(it.onBackPressedDispatcher.hasEnabledCallbacks()) }
        onScreen<NoteEditorActivity> { assertFalse(it.onBackPressedDispatcher.hasEnabledCallbacks()) }
    }
}
