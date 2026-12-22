package com.example.notepad.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.notepad.data.DayMath

/**
 * Moves the date-dependent widgets to the new day at local midnight, through a one-shot alarm
 * that [WidgetDayChangeReceiver] re-arms each time. The providers' `updatePeriodMillis` alone
 * isn't enough: it isn't tied to midnight and the system may defer it.
 *
 * The alarm is a non-wakeup one on purpose. Nobody sees a widget while the device sleeps, and an
 * alarm that came due meanwhile is delivered when the device next wakes, so waking it every
 * midnight would only cost battery.
 *
 * [PickedNoteWidgetProvider] isn't included: nothing it shows depends on the date.
 */
object WidgetDayChange {

    const val ACTION_MIDNIGHT = "com.example.notepad.action.WIDGET_MIDNIGHT"
    private const val REQUEST_CODE = 1004

    /** Without exact-alarm access; 10 minutes is the shortest window Android 12+ honors. */
    private const val INEXACT_WINDOW_MILLIS = 10 * 60 * 1000L

    private val dateProviders = listOf(
        TodayNotesWidgetProvider::class.java,
        TodayNotes1x1WidgetProvider::class.java,
        TodayNotes2x2WidgetProvider::class.java,
        TodayNotesSummaryWidgetProvider::class.java
    )

    /** The midnight this process last armed the alarm for, 0 if none. */
    @Volatile private var armedFor = 0L

    /** (Re)arms the alarm for the next midnight, or cancels it when no date widget is placed. */
    fun arm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val manager = AppWidgetManager.getInstance(context)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            midnightIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (dateProviders.all { manager.getAppWidgetIds(ComponentName(context, it)).isEmpty() }) {
            armedFor = 0L
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
            return
        }

        val trigger = DayMath.nextMidnight(System.currentTimeMillis())
        armedFor = trigger
        val canUseExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        if (canUseExact) {
            alarmManager.setExact(AlarmManager.RTC, trigger, pendingIntent)
        } else {
            alarmManager.setWindow(AlarmManager.RTC, trigger, INEXACT_WINDOW_MILLIS, pendingIntent)
        }
    }

    /** Called after any widget broadcast (placed, periodic update, removed...). If a midnight has
     *  passed whose alarm is still waiting for the device to wake, re-arming would replace that
     *  alarm and lose its refresh for the other widgets, so run it now instead. */
    fun onWidgetEvent(context: Context) {
        if (armedFor in 1..System.currentTimeMillis()) context.sendBroadcast(midnightIntent(context))
        arm(context)
    }

    /** Redraws every placed date widget; returns once all of them have been handed over. */
    suspend fun refresh(context: Context) {
        TodayNotes1x1WidgetProvider.refresh(context)
        TodayNotesWidgetProvider.refresh(context)
        TodayNotes2x2WidgetProvider.refresh(context)
        TodayNotesSummaryWidgetProvider.refreshNow(context)
    }

    private fun midnightIntent(context: Context): Intent =
        Intent(context, WidgetDayChangeReceiver::class.java).setAction(ACTION_MIDNIGHT)
}
