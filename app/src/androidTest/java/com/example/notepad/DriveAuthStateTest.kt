package com.example.notepad

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility
import androidx.test.espresso.matcher.ViewMatchers.Visibility
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.notepad.data.drive.DriveAccount
import com.example.notepad.data.drive.DriveAuth
import com.example.notepad.ui.DriveSyncActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The remembered Drive account ([DriveAuth]) and what the sync screen shows for it, with a made-up
 *  account: nothing here talks to Google. */
@RunWith(AndroidJUnit4::class)
class DriveAuthStateTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val account = DriveAccount("someone@example.com", "Someone")

    @Before
    fun resetState() {
        TestPrereqs.resetAppState()
        DriveAuth.signOut(context)
    }

    @After
    fun signOut() = DriveAuth.signOut(context)

    @Test
    fun account_isRememberedUntilSignOut() {
        DriveAuth.saveAccount(context, account)
        assertEquals(account, DriveAuth.account(context))

        DriveAuth.signOut(context)
        assertNull(DriveAuth.account(context))
    }

    @Test
    fun signingInAgain_clearsTheAuthorizationRequest() {
        DriveAuth.saveAccount(context, account)
        DriveAuth.setNeedsAuthorization(context, true)

        DriveAuth.saveAccount(context, account)

        assertFalse(DriveAuth.needsAuthorization(context))
    }

    @Test
    fun syncScreen_signedIn_offersToSync() {
        DriveAuth.saveAccount(context, account)

        ActivityScenario.launch(DriveSyncActivity::class.java).use {
            onView(withId(R.id.accountEmailView)).check(matches(withText(account.email)))
            onView(withId(R.id.needsAuthorizationView)).check(matches(withEffectiveVisibility(Visibility.GONE)))
            onView(withId(R.id.syncNowButton)).check(matches(withText(R.string.drive_sync_now)))
        }
    }

    @Test
    fun syncScreen_accessLost_asksToSignInAgain() {
        DriveAuth.saveAccount(context, account)
        DriveAuth.setNeedsAuthorization(context, true)

        ActivityScenario.launch(DriveSyncActivity::class.java).use {
            onView(withId(R.id.needsAuthorizationView)).check(matches(isDisplayed()))
            onView(withId(R.id.syncNowButton)).check(matches(withText(R.string.drive_sign_in_again)))
        }
    }
}
