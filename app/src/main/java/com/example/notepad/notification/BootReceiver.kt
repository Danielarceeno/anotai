package com.example.notepad.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.notepad.data.NoteZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Sets the daily reminder -- and every note's own exact-time alarm, if it has one (see
 *  [NoteReminderScheduler]) -- again after anything that drops alarms or changes what "9:00" means:
 *  a reboot, an app update, a clock or time-zone change. Every alarm replaces its previous one, so
 *  running this more than needed never duplicates a reminder. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> Unit
            else -> return
        }
        ReminderScheduler.scheduleNext(context)

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                NoteZone.update(context)
                val windowOpen = NoteReminderScheduler.rescheduleAll(context)
                // Not for a clock change: the network corrects the clock all the time and each one
                // would alert again, while an alarm it jumps over is delivered by the system itself.
                if (windowOpen && intent.action != Intent.ACTION_TIME_CHANGED) ReminderNotifier.checkAndNotify(context)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
