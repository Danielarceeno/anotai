package com.example.notepad.data.drive

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import com.google.api.client.http.HttpExecuteInterceptor
import com.google.api.client.http.HttpRequest
import com.google.api.client.http.HttpRequestInitializer
import com.google.api.client.http.HttpUnsuccessfulResponseHandler
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The Google account the notes are synced with. [email] is only null if Google didn't report it,
 *  in which case Google's own default account for this app is used. */
data class DriveAccount(val email: String?, val displayName: String?)

/** Google won't hand out a token until the user goes through its screen again: access was removed
 *  or expired, or the account is gone from this device. Retrying in the background can't fix it. */
class DriveAuthorizationRequiredException : IOException("Google Drive access has to be authorized again")

/**
 * Access to the user's Drive app-data folder through [AuthorizationClient], the replacement for
 * the deprecated Google Sign-In API. The app doesn't need to know who the user is, only to be
 * allowed that one scope, so there's no Credential Manager sign-in here -- and so no web client ID
 * either: Google matches the app by package name + signing SHA-1, like before.
 *
 * [AuthorizationClient] doesn't say which account was picked, so it's asked from Drive once, right
 * after the user authorizes ([fetchAccount]), and remembered here.
 */
object DriveAuth {
    private const val APP_NAME = "Anotaí"
    private const val GOOGLE_ACCOUNT_TYPE = "com.google"
    private const val TIMEOUT_SECONDS = 60L
    private const val PREFS_NAME = "drive_account_prefs"
    private const val KEY_SIGNED_IN = "signed_in"
    private const val KEY_EMAIL = "email"
    private const val KEY_DISPLAY_NAME = "display_name"
    private const val KEY_NEEDS_AUTHORIZATION = "needs_authorization"
    private const val KEY_LEGACY_CHECKED = "legacy_sign_in_checked"

    fun client(context: Context): AuthorizationClient = Identity.getAuthorizationClient(context)

    /** For the sign-in button: always lets the user pick the account, also after a sign-out. */
    fun signInRequest(): AuthorizationRequest = requestBuilder()
        .setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
        .build()

    private fun requestBuilder() =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DriveScopes.DRIVE_APPDATA)))

    /** The account the user signed in with, or null. It may still need [needsAuthorization]. */
    @Synchronized
    fun account(context: Context): DriveAccount? {
        val prefs = prefs(context)
        if (!prefs.getBoolean(KEY_LEGACY_CHECKED, false)) importLegacySignIn(context)
        if (!prefs.getBoolean(KEY_SIGNED_IN, false)) return null
        return DriveAccount(prefs.getString(KEY_EMAIL, null), prefs.getString(KEY_DISPLAY_NAME, null))
    }

    @Synchronized
    fun saveAccount(context: Context, account: DriveAccount) {
        prefs(context).edit()
            .putBoolean(KEY_LEGACY_CHECKED, true)
            .putBoolean(KEY_SIGNED_IN, true)
            .putString(KEY_EMAIL, account.email)
            .putString(KEY_DISPLAY_NAME, account.displayName)
            .putBoolean(KEY_NEEDS_AUTHORIZATION, false)
            .apply()
    }

    /** Forgets the account on this device only. Deliberately not
     *  [AuthorizationClient.revokeAccess]: that takes the app's access away on the user's other
     *  devices as well, and they'd stop syncing. */
    @Synchronized
    fun signOut(context: Context) {
        prefs(context).edit().clear().putBoolean(KEY_LEGACY_CHECKED, true).apply()
    }

    fun needsAuthorization(context: Context): Boolean = prefs(context).getBoolean(KEY_NEEDS_AUTHORIZATION, false)

    fun setNeedsAuthorization(context: Context, needed: Boolean) {
        if (needsAuthorization(context) != needed) {
            prefs(context).edit().putBoolean(KEY_NEEDS_AUTHORIZATION, needed).apply()
        }
    }

    /** Someone signed in with the old API (app version 1.0) stays signed in: only the account is
     *  taken over, the access they granted is kept by Google. The one remaining use of that API; it
     *  is gone from play-services-auth 22, so this has to go before moving to that version. */
    @Suppress("DEPRECATION")
    private fun importLegacySignIn(context: Context) {
        val legacy = GoogleSignIn.getLastSignedInAccount(context)
        if (legacy != null && GoogleSignIn.hasPermissions(legacy, Scope(DriveScopes.DRIVE_APPDATA))) {
            saveAccount(context, DriveAccount(legacy.email, legacy.displayName))
        } else {
            prefs(context).edit().putBoolean(KEY_LEGACY_CHECKED, true).apply()
        }
    }

    /** The token in [result], or null if the user has to act first, or left the Drive box unticked. */
    fun usableToken(result: AuthorizationResult): String? =
        usableToken(result.hasResolution(), result.accessToken, result.grantedScopes)

    internal fun usableToken(hasResolution: Boolean, token: String?, grantedScopes: List<String>): String? =
        token?.takeIf { !hasResolution && (grantedScopes.isEmpty() || DriveScopes.DRIVE_APPDATA in grantedScopes) }

    /** Whether a failed silent authorization needs the user, as opposed to being worth a retry. */
    internal fun needsUser(statusCode: Int): Boolean =
        statusCode == CommonStatusCodes.SIGN_IN_REQUIRED ||
            statusCode == CommonStatusCodes.INVALID_ACCOUNT ||
            statusCode == CommonStatusCodes.RESOLUTION_REQUIRED

    /** A token for [account] without showing anything (Google caches it). Blocks, so never on the
     *  main thread. */
    private fun accessToken(context: Context, account: DriveAccount): String {
        val request = requestBuilder()
        account.email?.let { request.setAccount(Account(it, GOOGLE_ACCOUNT_TYPE)) }
        val token = try {
            usableToken(Tasks.await(client(context).authorize(request.build()), TIMEOUT_SECONDS, TimeUnit.SECONDS))
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause !is ApiException || !needsUser(cause.statusCode)) {
                throw IOException("Couldn't get a Google Drive token", cause)
            }
            null
        } catch (e: TimeoutException) {
            throw IOException("Couldn't get a Google Drive token", e)
        }
        setNeedsAuthorization(context, token == null)
        return token ?: throw DriveAuthorizationRequiredException()
    }

    private fun discardToken(context: Context, token: String) {
        val request = ClearTokenRequest.builder().setToken(token).build()
        try {
            Tasks.await(client(context).clearToken(request), TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw IOException("Couldn't clear an expired Google Drive token", e.cause)
        } catch (e: TimeoutException) {
            throw IOException("Couldn't clear an expired Google Drive token", e)
        }
    }

    fun driveService(context: Context, account: DriveAccount): Drive =
        driveService(DriveTokenInitializer({ accessToken(context, account) }, { discardToken(context, it) }))

    private fun driveService(initializer: HttpRequestInitializer): Drive =
        Drive.Builder(NetHttpTransport(), GsonFactory.getDefaultInstance(), initializer)
            .setApplicationName(APP_NAME)
            .build()

    /** Whose Drive a just-issued [token] opens. Blocks, like any Drive call. */
    fun fetchAccount(token: String): DriveAccount {
        val user = driveService(DriveTokenInitializer({ token }, {}))
            .about().get().setFields("user(displayName, emailAddress)").execute().user
        return DriveAccount(user?.emailAddress, user?.displayName)
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}

/** Signs each Drive request with [token]. On a 401 (expired or withdrawn before Google's cache
 *  noticed) it drops that token with [discard] and tries once more with a new one. */
internal class DriveTokenInitializer(
    private val token: () -> String,
    private val discard: (String) -> Unit
) : HttpRequestInitializer {
    override fun initialize(request: HttpRequest) {
        var sent = ""
        var retried = false
        request.interceptor = HttpExecuteInterceptor {
            sent = token()
            it.headers.authorization = "Bearer $sent"
        }
        request.unsuccessfulResponseHandler = HttpUnsuccessfulResponseHandler { _, response, _ ->
            if (response.statusCode != 401 || retried) return@HttpUnsuccessfulResponseHandler false
            retried = true
            discard(sent)
            true
        }
    }
}
