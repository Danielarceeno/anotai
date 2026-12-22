package com.example.notepad.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.view.Window
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import com.example.notepad.security.LockState
import com.example.notepad.security.SecurityPrefs

/**
 * Base class for every Activity that shows note content or any other in-app screen, except
 * [CalendarActivity] and [LockActivity] themselves (see below). Provides [redirectToLockScreenIfLocked],
 * which a subclass calls at the very top of its own `onCreate` (right after `super.onCreate(...)`,
 * before inflating any view or touching the database) and `onResume` (for any Activity that can
 * sit on screen across an auto-lock timeout elapsing -- i.e. all of them).
 *
 * Before this existed, [CalendarActivity] was the *only* place this check ran -- every other
 * Activity trusted that the user could only have reached it by passing through the calendar's
 * lock gate first. That assumption had two real holes (see DEV_LOG.md Session 13):
 * 1. Sitting in any other screen (a note, the notes list, Trash, Settings, Drive sync, Folders) while the
 *    auto-lock window elapsed never re-prompted for the PIN on returning to it -- only
 *    `CalendarActivity.onResume` checked, and coming back to a *different* screen never passes
 *    through there.
 * 2. [SearchActivity] and [PickedNoteWidgetConfigActivity] are both `exported="true"` (required
 *    so the system search box / widget host can reach them) and had no check at all -- either
 *    one could be launched directly via an explicit `Intent`, with zero permission required, and
 *    both show a list of notes. A complete bypass of the PIN lock from outside this app entirely.
 *
 * Not applied to [CalendarActivity] itself: it already has its own, slightly different version
 * of this same check (passing along a pending launcher-shortcut action on first launch, which
 * none of these other screens need) and is already covered by its own tests -- left as-is to
 * avoid touching verified, working code for no behavioral gain. Not applied to [LockActivity]
 * itself for the obvious reason (it *is* the lock screen).
 */
abstract class LockGuardedActivity : AppCompatActivity() {

    /** True while this screen shows a note that has its own password, which hides the screen from
     *  screenshots and recent apps even with no app PIN set. */
    protected open val showsPasswordProtectedNote: Boolean get() = false

    override fun onResume() {
        super.onResume()
        updateSecureFlag()
    }

    protected fun updateSecureFlag() = window.applySecureFlag(this, showsPasswordProtectedNote)

    /** Redirects to [LockActivity] and finishes this Activity if the PIN lock is on and
     *  currently locked. Returns true in that case -- the caller must return immediately
     *  afterward without doing anything else (inflating a view, reading from the database,
     *  binding adapters, ...), the same way [CalendarActivity]'s own check already does.
     *  [shared] is text not saved anywhere yet: the lock screen opens it in the editor afterward. */
    protected fun redirectToLockScreenIfLocked(shared: SharedNote? = null): Boolean {
        if (SecurityPrefs.isPinEnabled(this) && LockState.isLocked(this)) {
            val lockScreen = Intent(this, LockActivity::class.java)
            shared?.putInto(lockScreen)
            startActivity(lockScreen)
            finish()
            return true
        }
        return false
    }

    // Everything below feeds LockState's inactivity clock; markActive never unlocks anything.

    override fun onUserInteraction() {
        super.onUserInteraction()
        LockState.markActive(this)
    }

    override fun onPause() {
        super.onPause()
        LockState.markActive(this)
    }

    /** Soft-keyboard text goes straight to the focused field without triggering
     *  [onUserInteraction], so writing a long note without touching the screen would otherwise
     *  count as inactivity. */
    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        val typingWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = LockState.markActive(this@LockGuardedActivity)
        }
        (currentFocus as? EditText)?.addTextChangedListener(typingWatcher)
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            (old as? EditText)?.removeTextChangedListener(typingWatcher)
            (new as? EditText)?.let {
                it.removeTextChangedListener(typingWatcher)
                it.addTextChangedListener(typingWatcher)
            }
        }
    }
}

/** Keeps this window out of screenshots, screen recordings and the recent-apps preview while the app
 *  PIN lock is on (or [alwaysSecure]), and allows them again otherwise. An extension, rather than
 *  part of [LockGuardedActivity], for [CalendarActivity] (not a subclass) and [DayNotesPanel]: a
 *  dialog has its own window, which doesn't inherit the flag from the Activity's. */
internal fun Window.applySecureFlag(context: Context, alwaysSecure: Boolean = false) {
    val secure = alwaysSecure || SecurityPrefs.isPinEnabled(context)
    setFlags(if (secure) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE)
}
