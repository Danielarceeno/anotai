package com.example.notepad.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.notepad.NotepadApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Everything that can change which day the widgets should show, or drop the alarm that tracks it
 *  (see [WidgetDayChange]): midnight itself, a clock or time-zone change, a reboot, an app update. */
class WidgetDayChangeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            WidgetDayChange.ACTION_MIDNIGHT,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> Unit
            else -> return
        }
        val appContext = context.applicationContext
        // Before the refresh, so a failure there can't break the chain.
        WidgetDayChange.arm(appContext)

        val pendingResult = goAsync()
        NotepadApplication.applicationScope.launch(Dispatchers.IO) {
            try {
                WidgetDayChange.refresh(appContext)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
