package com.example.notepad

import android.app.PendingIntent
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.widget.TodayNotes1x1WidgetProvider
import com.example.notepad.widget.WidgetDayChange
import com.example.notepad.widget.WidgetDayChangeReceiver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression guard for "the widget stays on the previous day until I tap it": the midnight alarm
 * exists exactly while a date widget is placed, and every event that can change the day or drop
 * that alarm reaches [WidgetDayChangeReceiver]. How the next midnight is computed is covered on the
 * JVM by `DayMathTest`; the actual rollover on a launcher is in docs/MANUAL_TEST_CHECKLIST.md.
 */
@RunWith(AndroidJUnit4::class)
class WidgetDayChangeTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val host = AppWidgetHost(context, 4242)

    @Before
    fun noWidgets() {
        host.deleteHost()
        // Another host (a real launcher) may hold one of this app's widgets on a dev device.
        val manager = AppWidgetManager.getInstance(context)
        assumeTrue(
            manager.installedProviders
                .filter { it.provider.packageName == context.packageName }
                .all { manager.getAppWidgetIds(it.provider).isEmpty() }
        )
        WidgetDayChange.arm(context)
    }

    @After
    fun cleanUp() {
        host.deleteHost()
        WidgetDayChange.arm(context)
    }

    @Test
    fun withoutWidgets_noAlarmIsArmed() {
        assertFalse(isArmed())
    }

    @Test
    fun placingAWidget_armsTheAlarm_andRemovingTheLastOneCancelsIt() {
        val widgetId = host.allocateAppWidgetId()
        shell("appwidget grantbind --package ${context.packageName} --user 0")
        val bound = AppWidgetManager.getInstance(context)
            .bindAppWidgetIdIfAllowed(widgetId, ComponentName(context, TodayNotes1x1WidgetProvider::class.java))
        assumeTrue("this device doesn't let the shell grant widget binding", bound)

        // No direct arm() call: placing/removing has to do it through the provider's broadcasts.
        assertTrue("alarm armed after placing a widget", waitUntil { isArmed() })
        host.deleteAppWidgetId(widgetId)
        assertTrue("alarm cancelled after removing the last widget", waitUntil { !isArmed() })
    }

    @Test
    fun receiver_isRegisteredForEveryDayChangingBroadcast_andNotExported() {
        listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED
        ).forEach { action ->
            val matches = context.packageManager
                .queryBroadcastReceivers(Intent(action).setPackage(context.packageName), 0)
                .filter { it.activityInfo.name == WidgetDayChangeReceiver::class.java.name }
            assertEquals("receivers for $action", 1, matches.size)
            assertFalse(matches.single().activityInfo.exported)
        }
    }

    /** [WidgetDayChange.arm] cancels the PendingIntent along with the alarm, so its existence
     *  mirrors the alarm's. Request code and action must match the ones used there. */
    private fun isArmed(): Boolean = PendingIntent.getBroadcast(
        context,
        1004,
        Intent(context, WidgetDayChangeReceiver::class.java).setAction(WidgetDayChange.ACTION_MIDNIGHT),
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
    ) != null

    private fun waitUntil(condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(100)
        }
        return condition()
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes() }
    }
}
