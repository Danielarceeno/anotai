package com.example.notepad.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.notepad.R
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.DayMath
import com.example.notepad.data.Note
import com.example.notepad.data.NoteRepository
import com.example.notepad.ui.CalendarActivity
import com.example.notepad.ui.takeWhole
import java.util.Calendar

enum class ReminderCheckResult { NOTHING_DUE, NOTIFIED, SNOOZED, PERMISSION_DENIED }

/**
 * Shared by [DailyReminderReceiver] (the scheduled 9am check) and
 * [com.example.notepad.ui.CalendarActivity] (an immediate check every time the app is opened,
 * so a reminder doesn't depend solely on AlarmManager actually firing -- OEM battery managers
 * routinely kill or delay background alarms, which is the #1 reason this notification was
 * reported as "never showing up").
 */
object ReminderNotifier {

    /** [silent] updates the notification without the sound, for when the user is acting on it. */
    suspend fun checkAndNotify(context: Context, silent: Boolean = false): ReminderCheckResult {
        if (!ReminderPrefs.isEnabled(context)) {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
            return ReminderCheckResult.NOTHING_DUE
        }

        val db = AppDatabase.getInstance(context)
        val repository = NoteRepository(db.noteDao(), context.applicationContext, db.noteTombstoneDao())
        val todayStart = DayMath.startOfToday()

        val nowMinutes = minutesOfDay()
        val notesToday = repository.getAllReminders().filter { ReminderRules.isDue(it, todayStart, nowMinutes) }
        if (notesToday.isEmpty()) {
            // Nothing left to do today: drop the ongoing notification instead of leaving it
            // stuck forever, e.g. right after the last note of the day gets marked done.
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
            return ReminderCheckResult.NOTHING_DUE
        }

        if (ReminderRules.isSnoozed(ReminderPrefs.getSnoozedUntil(context), System.currentTimeMillis())) {
            return ReminderCheckResult.SNOOZED
        }

        return showNotification(context, notesToday, todayStart, silent)
    }

    fun minutesOfDay(): Int = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }

    fun isNotificationPermissionGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Matches the reference screenshot's lock-screen notification: a
     * "[count] <first note>" title with a "Today's notes" subtext, expanding
     * to the full text of what's due.
     */
    @Suppress("MissingPermission") // guarded above: isNotificationPermissionGranted() returns early when POST_NOTIFICATIONS isn't granted
    private fun showNotification(
        context: Context, notes: List<Note>, dayStart: Long, silent: Boolean
    ): ReminderCheckResult {
        if (!isNotificationPermissionGranted(context)) return ReminderCheckResult.PERMISSION_DENIED
        ensureChannel(context)

        val first = notes.first()

        // Tapping the notification always opens today's day dialog (the same popup tapping
        // today on the calendar grid shows), whether it's one note or several -- never straight
        // into a note's own editor, so there's always a chance to see every task due today, mark
        // one done, etc. without first having to back out of whichever note happened to be first.
        val openIntent = Intent(context, CalendarActivity::class.java)
            .putExtra(CalendarActivity.EXTRA_OPEN_TODAY, true)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val contentIntent = PendingIntent.getActivity(
            context, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // A password-protected note's body never leaves the editor's unlock gate anywhere else in
        // the app (lists, day dialog and widgets all show this same placeholder) -- it used to be
        // printed here in full, in the shade, for anyone holding the unlocked phone to read.
        fun bodyPlainText(note: Note) = if (note.passwordHash.isNotEmpty()) {
            context.getString(R.string.note_locked_preview)
        } else {
            com.example.notepad.ui.NoteFormatting.plainText(note.body, note.isFormatted)
        }
        fun label(note: Note) = note.title.ifBlank { bodyPlainText(note).take(60) }

        val titleText = "[${notes.size}] ${label(first)}"
        val bigText = if (notes.size == 1) {
            bodyPlainText(first).ifBlank { first.title }
        } else {
            notes.joinToString("\n") { label(it) }
        }

        // Always one note, the first listed, and named on the button when there are others: "Done"
        // next to a list would otherwise read as completing all of them.
        val doneLabel = if (notes.size == 1) {
            context.getString(R.string.notification_done)
        } else {
            val name = label(first).replace(Regex("\\s+"), " ").trim()
            val shortName = name.takeWhole(DONE_LABEL_LENGTH)
            context.getString(R.string.notification_done_first, if (shortName == name) name else "$shortName…")
        }

        // A redacted stand-in shown on a secure lockscreen instead of the real title/body, so a
        // note's actual content never appears there regardless of the device's own "show full
        // notification content on lockscreen" setting. Just the app name, no subtext -- the
        // lockscreen isn't the place to announce there's something due.
        val iconColor = ContextCompat.getColor(context, R.color.notification_icon_color)

        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(iconColor)
            .setContentTitle(context.getString(R.string.notification_hidden_title))
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(iconColor)
            .setContentTitle(titleText)
            .setContentText(bigText)
            .setSubText(context.getString(R.string.notification_subtext))
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            // Stays put (can't be swiped away) until every note due today is marked done,
            // at which point checkAndNotify() above cancels it -- not auto-cancel-on-tap,
            // since the point is to keep nagging until the day's tasks are actually finished.
            .setOngoing(true)
            .setContentIntent(contentIntent)
            // DEFAULT, not HIGH: shows normally in the shade (with a sound) but never as a
            // heads-up popup over whatever the user is doing -- heads-up is reserved for
            // IMPORTANCE_HIGH channels, which this deliberately isn't (see ensureChannel below).
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            // PRIVATE + an explicit publicVersion: the lockscreen never reveals which note this
            // is or its content, independent of the device's own lockscreen notification setting.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setSilent(silent)
            .addAction(
                NotificationCompat.Action.Builder(
                    0, doneLabel, MarkDoneReceiver.pendingIntent(context, first.id, dayStart)
                )
                    // Changes a note, so on a locked phone Android 12+ asks to unlock it first.
                    .setAuthenticationRequired(true)
                    .build()
            )
            .addAction(
                0,
                context.getString(R.string.snooze_action),
                SnoozeReceiver.snoozeActionPendingIntent(context)
            )
            .build()

        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        return ReminderCheckResult.NOTIFIED
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        manager.createNotificationChannel(channel)
    }

    // "_v3": channel importance can't be changed in code once a channel exists on a device, so
    // dropping from IMPORTANCE_HIGH (v2) to IMPORTANCE_DEFAULT -- normal shade entry with a
    // sound, no heads-up popup over whatever the user is doing -- needs a new channel id to take
    // effect for existing installs.
    private const val CHANNEL_ID = "daily_reminders_v3"
    const val NOTIFICATION_ID = 2001
    private const val DONE_LABEL_LENGTH = 24
}
