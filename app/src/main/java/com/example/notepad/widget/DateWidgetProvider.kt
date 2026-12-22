package com.example.notepad.widget

import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent

/** Base of every widget that shows something about "today": keeps [WidgetDayChange]'s midnight
 *  alarm armed while at least one is placed, and cancelled once the last one is removed. */
abstract class DateWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        WidgetDayChange.onWidgetEvent(context.applicationContext)
    }
}
