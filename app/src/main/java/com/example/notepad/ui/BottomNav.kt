package com.example.notepad.ui

import android.app.Activity
import android.content.Intent
import com.example.notepad.R
import com.google.android.material.bottomnavigation.BottomNavigationView

/** The Calendar / Notes / Folders bar. Each tab is its own Activity, kept as at most one tab on
 *  top of [CalendarActivity]: "back" from Notes or Folders always lands on the calendar, however
 *  many times the user went back and forth between tabs. */
object BottomNav {

    fun setUp(activity: Activity, bar: BottomNavigationView, currentTab: Int) {
        bar.selectedItemId = currentTab
        bar.setOnItemSelectedListener { item ->
            if (item.itemId != currentTab) open(activity, item.itemId)
            // Never moves the highlight here: this screen's own tab must still be the one marked
            // when the user comes back to it.
            item.itemId == currentTab
        }
    }

    private fun open(activity: Activity, tab: Int) {
        // CLEAR_TOP + SINGLE_TOP: closes whatever is above the calendar and reuses it.
        val calendar = Intent(activity, CalendarActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val target = when (tab) {
            R.id.nav_notes -> Intent(activity, MainActivity::class.java)
            R.id.nav_folders -> Intent(activity, FoldersActivity::class.java).putExtra(FoldersActivity.EXTRA_AS_TAB, true)
            else -> null
        }
        val intents = if (activity is CalendarActivity) listOfNotNull(target) else listOfNotNull(calendar, target)
        intents.forEach { it.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION) }
        activity.startActivities(intents.toTypedArray())
    }
}
