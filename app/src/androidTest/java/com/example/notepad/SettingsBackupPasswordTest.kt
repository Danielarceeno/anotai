package com.example.notepad

import android.net.Uri
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.IdlingRegistry
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.BackupHelper
import com.example.notepad.data.Note
import com.example.notepad.ui.SettingsActivity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** The password dialogs around the manual export and import. The system's file picker is outside
 *  the app, so export is only followed up to it and import starts right after it. */
@RunWith(AndroidJUnit4::class)
class SettingsBackupPasswordTest {

    private val scenarioRule = ActivityScenarioRule(SettingsActivity::class.java)

    @get:Rule
    val ruleChain: TestRule = RuleChain.outerRule(TestPrereqs.resetStateRule()).around(scenarioRule)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.cacheDir, "settings-import-test.anotai")

    @Before
    fun setUp() {
        IdlingRegistry.getInstance().register(SettingsActivity.importIdlingResource)
    }

    @After
    fun tearDown() {
        IdlingRegistry.getInstance().unregister(SettingsActivity.importIdlingResource)
        file.delete()
    }

    private fun notes() = runBlocking { AppDatabase.getInstance(context).noteDao().getAllForExport() }

    private fun tryExportPassword(password: String, confirmation: String) {
        onView(withId(R.id.exportPasswordInput)).perform(scrollTo(), replaceText(password))
        onView(withId(R.id.confirmExportPasswordInput)).perform(scrollTo(), replaceText(confirmation))
        closeSoftKeyboard()
        onView(withId(android.R.id.button1)).perform(click())
    }

    private fun tryImportPassword(password: String) {
        onView(withId(R.id.importPasswordInput)).perform(replaceText(password))
        closeSoftKeyboard()
        onView(withId(android.R.id.button1)).perform(click())
    }

    @Test
    fun export_warnsAndRejectsAShortOrMistypedPassword() {
        onView(withId(R.id.exportRow)).perform(scrollTo(), click())
        onView(withText(R.string.export_password_message)).check(matches(isDisplayed()))
        onView(withText(R.string.export_password_forget_warning)).perform(scrollTo()).check(matches(isDisplayed()))
        onView(withId(android.R.id.button3)).check(matches(withText(R.string.export_without_password)))

        tryExportPassword("short", "short")
        onView(withId(R.id.exportPasswordErrorView)).check(matches(withText(R.string.export_password_too_short)))

        tryExportPassword("long enough", "long enougj")
        onView(withId(R.id.exportPasswordErrorView)).check(matches(withText(R.string.export_password_mismatch)))
    }

    @Test
    fun import_asksAgainAfterAWrongPassword_andThenBringsTheNotes() {
        runBlocking { BackupHelper.export(context, Uri.fromFile(file), listOf(Note(title = "Protected", body = "")), "right password") }
        scenarioRule.scenario.onActivity { it.importFrom(Uri.fromFile(file)) }

        tryImportPassword("wrong password")
        onView(withId(R.id.importPasswordErrorView)).perform(scrollTo()).check(matches(isDisplayed()))
        assertTrue(notes().isEmpty())

        tryImportPassword("right password")
        onView(withId(R.id.importPasswordInput)).check(doesNotExist())
        assertEquals(listOf("Protected"), notes().map { it.title })
    }

    @Test
    fun import_ofAPlainFile_asksForNothing() {
        runBlocking { BackupHelper.export(context, Uri.fromFile(file), listOf(Note(title = "Plain", body = ""))) }
        scenarioRule.scenario.onActivity { it.importFrom(Uri.fromFile(file)) }

        onView(withId(R.id.importPasswordInput)).check(doesNotExist())
        assertEquals(listOf("Plain"), notes().map { it.title })
    }
}
