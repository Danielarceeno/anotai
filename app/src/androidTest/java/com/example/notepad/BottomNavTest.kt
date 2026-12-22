package com.example.notepad

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.example.notepad.ui.CalendarActivity
import com.example.notepad.ui.FoldersActivity
import com.example.notepad.ui.MainActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BottomNavTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @get:Rule
    val permissionRule = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        GrantPermissionRule.grant()
    }

    @Before
    fun resetState() = TestPrereqs.resetAppState()

    @Test
    fun switchingTabs_marksTheRightOne_andBackAlwaysReturnsToTheCalendar() {
        withCalendarOpen {
            val calendar = awaitTop(CalendarActivity::class.java)
            tap(R.id.nav_notes)
            assertSelected(awaitTop(MainActivity::class.java), R.id.nav_notes)
            tap(R.id.nav_folders)
            assertSelected(awaitTop(FoldersActivity::class.java), R.id.nav_folders)
            tap(R.id.nav_notes)
            val notes = awaitTop(MainActivity::class.java)

            instrumentation.runOnMainSync { (notes as MainActivity).onBackPressedDispatcher.onBackPressed() }

            val back = awaitTop(CalendarActivity::class.java)
            assertEquals("the calendar must be reused, not stacked again", calendar, back)
            assertSelected(back, R.id.nav_calendar)
        }
    }

    @Test
    fun theCalendarTab_closesTheOtherOne() {
        withCalendarOpen {
            val calendar = awaitTop(CalendarActivity::class.java)
            tap(R.id.nav_folders)
            val folders = awaitTop(FoldersActivity::class.java)
            tap(R.id.nav_calendar)
            assertEquals(calendar, awaitTop(CalendarActivity::class.java))
            await("folders tab closed") { folders.isDestroyed }
        }
    }

    @Test
    fun insideAFolder_thereIsABackArrowInsteadOfTheBar() {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_FOLDER_ID, 7L).putExtra(MainActivity.EXTRA_FOLDER_NAME, "Work")
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            scenario.onActivity {
                assertEquals(View.GONE, it.findViewById<View>(R.id.bottomNav).visibility)
                assertNotNull(it.findViewById<MaterialToolbar>(R.id.toolbar).navigationIcon)
            }
        }
    }

    @Test
    fun foldersOpenedFromSettings_keepsItsBackArrow_butTheTabHasNone() {
        ActivityScenario.launch(FoldersActivity::class.java).use { scenario ->
            scenario.onActivity {
                assertEquals(View.GONE, it.findViewById<View>(R.id.bottomNav).visibility)
                assertNotNull(it.findViewById<MaterialToolbar>(R.id.toolbar).navigationIcon)
            }
        }
        val tab = Intent(context, FoldersActivity::class.java).putExtra(FoldersActivity.EXTRA_AS_TAB, true)
        ActivityScenario.launch<FoldersActivity>(tab).use { scenario ->
            scenario.onActivity {
                assertEquals(View.VISIBLE, it.findViewById<View>(R.id.bottomNav).visibility)
                assertNull(it.findViewById<MaterialToolbar>(R.id.toolbar).navigationIcon)
            }
        }
    }

    /** Not an ActivityScenario: it tracks its activity by intent, and loses the calendar once a tab
     *  brings it back with a new one. */
    private fun withCalendarOpen(block: () -> Unit) {
        context.startActivity(Intent(context, CalendarActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            block()
        } finally {
            top()?.let { instrumentation.runOnMainSync { it.finishAffinity() } }
        }
    }

    private fun top(): Activity? {
        var activity: Activity? = null
        instrumentation.runOnMainSync {
            activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
        }
        return activity
    }

    private fun tap(tab: Int) {
        val bar = top()!!.findViewById<BottomNavigationView>(R.id.bottomNav)
        instrumentation.runOnMainSync { bar.findViewById<View>(tab).performClick() }
    }

    private fun assertSelected(activity: Activity, tab: Int) =
        assertEquals(tab, activity.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId)

    private fun awaitTop(type: Class<out Activity>): Activity {
        await(type.simpleName) { type.isInstance(top()) }
        return top()!!
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for: $what" }
            Thread.sleep(50)
        }
    }
}
