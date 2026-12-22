package com.example.notepad

import android.content.Context
import android.widget.TextView
import androidx.core.content.pm.PackageInfoCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.notepad.ui.SettingsActivity
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Settings ends with the version of the build that's actually installed. */
@RunWith(AndroidJUnit4::class)
class SettingsVersionTest {

    @Before
    fun resetState() {
        TestPrereqs.resetAppState()
    }

    @Test
    fun showsInstalledVersionNameAndCode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val shown = activity.findViewById<TextView>(R.id.versionView).text.toString()
                assertTrue(shown, shown.contains(info.versionName!!))
                assertTrue(shown, shown.contains("(${PackageInfoCompat.getLongVersionCode(info)})"))
            }
        }
    }
}
