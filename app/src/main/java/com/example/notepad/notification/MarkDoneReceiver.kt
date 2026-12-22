package com.example.notepad.notification

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.NoteRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Backs the reminder notification's "Done" action: completes the one note the button named, on
 *  the day the notification was showing (even if it's tapped after midnight), then refreshes the
 *  notification with whatever is left. */
class MarkDoneReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val noteId = intent.getLongExtra(EXTRA_NOTE_ID, -1L)
        val dayStart = intent.getLongExtra(EXTRA_DAY_MILLIS, 0L)
        if (noteId == -1L || dayStart == 0L) return
        if (ReminderRules.isDoubleTap(noteId, lastDoneId, SystemClock.elapsedRealtime() - lastDoneAt)) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = AppDatabase.getInstance(context)
                NoteRepository(db.noteDao(), context.applicationContext, db.noteTombstoneDao())
                    .edit(noteId) { ReminderRules.markDone(it, dayStart) }
                ReminderNotifier.checkAndNotify(context, silent = true)
                // Counted from when the next note's button appeared, not from the tap itself.
                lastDoneId = noteId
                lastDoneAt = SystemClock.elapsedRealtime()
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val EXTRA_NOTE_ID = "note_id"
        private const val EXTRA_DAY_MILLIS = "day_millis"
        private const val REQUEST_CODE = 1004

        @Volatile private var lastDoneId = -1L
        @Volatile private var lastDoneAt = 0L

        /** Tests run back to back, so one's tap would look like the first half of another's. */
        @VisibleForTesting
        fun forgetLastTap() {
            lastDoneId = -1L
            lastDoneAt = 0L
        }

        fun intent(context: Context, noteId: Long, dayStart: Long): Intent =
            Intent(context, MarkDoneReceiver::class.java)
                // Extras don't tell PendingIntents apart, data does: without it, refreshing the
                // notification would re-aim a button already on screen at a different note.
                .setData(Uri.parse("reminder-done:$noteId/$dayStart"))
                .putExtra(EXTRA_NOTE_ID, noteId)
                .putExtra(EXTRA_DAY_MILLIS, dayStart)

        fun pendingIntent(context: Context, noteId: Long, dayStart: Long): PendingIntent =
            PendingIntent.getBroadcast(
                context, REQUEST_CODE, intent(context, noteId, dayStart),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
    }
}
