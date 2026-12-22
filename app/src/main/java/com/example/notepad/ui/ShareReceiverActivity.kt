package com.example.notepad.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.example.notepad.R

/**
 * Where text shared from other apps arrives (ACTION_SEND, text/plain). Exported, so it treats what
 * it gets as untrusted: only the subject and the text are read, as plain text, and passed on in a
 * new intent to the editor, which stays unexported. Shows nothing itself; the PIN lock is the
 * editor's own check, which hands the text to the lock screen and gets it back afterward.
 */
class ShareReceiverActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Reopened from the recent apps list, which repeats the old share: it's already a note.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) {
            startActivity(Intent(this, CalendarActivity::class.java))
        } else {
            openEditor(sharedNote())
        }
        finish()
    }

    private fun sharedNote(): SharedNote? {
        // The intent filter doesn't apply to intents aimed straight at this class.
        if (intent.action != Intent.ACTION_SEND || intent.type?.startsWith("text/plain") != true) return null
        return try {
            SharedNote.parse(
                intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString(),
                intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            )
        } catch (e: RuntimeException) {
            null // extras that can't be unpacked, e.g. an object of a class this app doesn't have
        }
    }

    private fun openEditor(shared: SharedNote?) {
        if (shared == null) {
            Toast.makeText(this, R.string.share_nothing_to_save, Toast.LENGTH_SHORT).show()
            return
        }
        if (shared.truncated) Toast.makeText(this, R.string.share_text_shortened, Toast.LENGTH_LONG).show()
        startActivity(shared.putInto(Intent(this, NoteEditorActivity::class.java)))
    }
}
