package com.example.notepad

import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.IdlingRegistry
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.action.ViewActions.typeText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.Visibility
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.notepad.security.SecurityPrefs
import com.example.notepad.ui.SettingsActivity
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * Both flows here need a PIN already set *before* `SettingsActivity` launches, since its
 * `onCreate` reads [SecurityPrefs.isPinEnabled] exactly once to decide `pinLockSwitch`'s initial
 * state and whether `changePinRow`/`autoLockRow` show at all -- seeding it from a plain `@Before`
 * (which runs *after* `ActivityScenarioRule` has already launched, per this project's own
 * documented lesson) would be too late. [RuleChain] runs the seeding rule, then the launch.
 *
 * Both flows ask for the current PIN first. They used not to, and these tests used to assert that
 * a single tap was enough to remove the lock.
 */
@RunWith(AndroidJUnit4::class)
class SettingsChangeAndRemovePinTest {

    private val seedPinRule = TestRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                TestPrereqs.resetAppState()
                SecurityPrefs.setPin(InstrumentationRegistry.getInstrumentation().targetContext, "1111")
                base.evaluate()
            }
        }
    }

    @get:Rule
    val ruleChain: TestRule = RuleChain.outerRule(seedPinRule).around(ActivityScenarioRule(SettingsActivity::class.java))

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The PIN check runs off the main thread; see [SettingsActivity.pinCheckIdlingResource]. */
    @Before
    fun registerIdlingResource() {
        IdlingRegistry.getInstance().register(SettingsActivity.pinCheckIdlingResource)
    }

    @After
    fun unregisterIdlingResource() {
        IdlingRegistry.getInstance().unregister(SettingsActivity.pinCheckIdlingResource)
    }

    // Both rows sit inside a plain ScrollView, which click() alone does not auto-scroll to -- see
    // SettingsSetPinDialogTest.openSetPinDialog's identical comment.
    private fun tapChangePin() = onView(withId(R.id.changePinRow)).perform(scrollTo(), click())
    private fun tapPinSwitch() = onView(withId(R.id.pinLockSwitch)).perform(scrollTo(), click())

    private fun submitCurrentPin(pin: String) {
        onView(withId(R.id.currentPinInput)).perform(typeText(pin))
        closeSoftKeyboard()
        onView(withId(android.R.id.button1)).perform(click())
    }

    private fun cancelDialog() = onView(withId(android.R.id.button2)).perform(click())

    private fun assertPinUntouched() {
        assertTrue("The PIN must still be the original one", SecurityPrefs.checkPin(context, "1111"))
        onView(withId(R.id.pinLockSwitch)).check(matches(isChecked()))
        onView(withId(R.id.changePinRow)).check(matches(withEffectiveVisibility(Visibility.VISIBLE)))
    }

    @Test
    fun changingThePin_withTheCurrentOne_replacesIt() {
        tapChangePin()
        submitCurrentPin("1111")
        onView(withId(R.id.newPinInput)).perform(typeText("2222"))
        onView(withId(R.id.confirmPinInput)).perform(typeText("2222"))
        closeSoftKeyboard()
        onView(withId(android.R.id.button1)).perform(click())

        assertFalse("The old PIN must stop working once changed", SecurityPrefs.checkPin(context, "1111"))
        assertTrue("The new PIN must work", SecurityPrefs.checkPin(context, "2222"))
    }

    @Test
    fun changingThePin_withAWrongCurrentOne_showsAnError_andChangesNothing() {
        tapChangePin()
        submitCurrentPin("9999")

        // Still on the "current PIN" dialog, not moved on to choosing a new one.
        onView(withId(R.id.currentPinErrorView)).check(matches(isDisplayed()))
        cancelDialog()
        assertPinUntouched()
    }

    @Test
    fun turningOffTheSwitch_withTheCurrentPin_removesIt_andHidesDependentRows() {
        tapPinSwitch()
        assertTrue("Tapping the switch alone must not remove the PIN", SecurityPrefs.isPinEnabled(context))
        submitCurrentPin("1111")

        // Checked first: it waits for the background PIN check, the plain asserts below don't.
        onView(withId(R.id.changePinRow)).check(matches(withEffectiveVisibility(Visibility.GONE)))
        assertFalse(SecurityPrefs.isPinEnabled(context))
        assertFalse(SecurityPrefs.checkPin(context, "1111"))
    }

    @Test
    fun turningOffTheSwitch_withAWrongPin_thenCancelling_keepsTheLockOn() {
        tapPinSwitch()
        submitCurrentPin("9999")

        onView(withId(R.id.currentPinErrorView)).check(matches(isDisplayed()))
        cancelDialog()
        assertPinUntouched()
    }

    @Test
    fun turningOffTheSwitch_thenCancelling_putsTheSwitchBack() {
        tapPinSwitch()
        cancelDialog()
        assertPinUntouched()
    }
}
