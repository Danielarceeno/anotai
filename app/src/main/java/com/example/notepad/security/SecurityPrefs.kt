package com.example.notepad.security

import android.content.Context
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import java.security.MessageDigest
import com.example.notepad.security.PasswordHasher.fromHex
import com.example.notepad.security.PasswordHasher.toHex

/** Whether the app is locked behind a PIN, and the (hashed, never stored in plain text) PIN itself. */
object SecurityPrefs {
    private const val PREFS_NAME = "security_prefs"
    private const val KEY_PIN_HASH = "pin_hash"
    private const val KEY_PIN_SALT = "pin_salt"
    private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
    private const val KEY_AUTO_LOCK_MINUTES = "auto_lock_minutes"

    /** -1 means "never" (the pre-existing behavior: stays unlocked for the process's whole life). */
    const val AUTO_LOCK_NEVER = -1
    const val DEFAULT_AUTO_LOCK_MINUTES = 5

    fun getAutoLockMinutes(context: Context): Int =
        prefs(context).getInt(KEY_AUTO_LOCK_MINUTES, DEFAULT_AUTO_LOCK_MINUTES)

    fun setAutoLockMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt(KEY_AUTO_LOCK_MINUTES, minutes).apply()
    }

    // A PIN is typically 4-6 digits, i.e. only 10,000-1,000,000 possibilities -- trivial to
    // brute-force offline from an unsalted single-round hash if the SharedPreferences file is
    // ever extracted (rooted device, backup, etc). A per-install random salt plus PBKDF2 with a
    // deliberately slow iteration count (see [PasswordHasher]) makes precomputation (rainbow
    // tables) useless and brute force expensive, at a cost of a few milliseconds per legitimate
    // unlock attempt.

    fun isPinEnabled(context: Context): Boolean = prefs(context).contains(KEY_PIN_HASH)

    fun setPin(context: Context, pin: String) {
        val salt = PasswordHasher.randomSalt()
        prefs(context).edit()
            .putString(KEY_PIN_HASH, PasswordHasher.hash(pin, salt))
            .putString(KEY_PIN_SALT, salt.toHex())
            .apply()
    }

    fun clearPin(context: Context) {
        prefs(context).edit().remove(KEY_PIN_HASH).remove(KEY_PIN_SALT).remove(KEY_BIOMETRIC_ENABLED).apply()
    }

    /** Fingerprint/face unlock, only meaningful as a shortcut on top of an existing PIN. */
    fun isBiometricEnabled(context: Context): Boolean =
        isPinEnabled(context) && prefs(context).getBoolean(KEY_BIOMETRIC_ENABLED, false)

    fun setBiometricEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BIOMETRIC_ENABLED, enabled).apply()
    }

    fun checkPin(context: Context, pin: String): Boolean {
        val saltHex = prefs(context).getString(KEY_PIN_SALT, null) ?: return legacyCheckPin(context, pin)
        val storedHash = prefs(context).getString(KEY_PIN_HASH, null) ?: return false
        return PasswordHasher.matches(pin, saltHex.fromHex(), storedHash)
    }

    /** Falls back to the pre-salt unsalted-SHA-256 scheme for a PIN set before this upgrade,
     *  then immediately re-saves it salted so it's migrated on the very next successful unlock. */
    private fun legacyCheckPin(context: Context, pin: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256").digest(pin.toByteArray())
        val legacyHash = digest.joinToString("") { "%02x".format(it) }
        val matches = prefs(context).getString(KEY_PIN_HASH, null) == legacyHash
        if (matches) setPin(context, pin)
        return matches
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}

/** In-memory only: tracks when the unlocked app was last *used*, not just whether it was ever
 *  unlocked, so a PIN-protected session expires after [SecurityPrefs.getAutoLockMinutes] of
 *  inactivity instead of staying unlocked for the rest of the process's life. */
object LockState {
    /** Testability seam (null outside tests): lets a test move time forward without waiting. */
    @VisibleForTesting internal var clockForTesting: (() -> Long)? = null

    // elapsedRealtime: keeps counting while the device sleeps, and changing the clock in the
    // system settings can't rewind it.
    private val timer = InactivityTimer { clockForTesting?.invoke() ?: SystemClock.elapsedRealtime() }

    fun markUnlocked() = timer.start()

    /** Call when the user does something in the app. Only prolongs a session that is still
     *  unlocked: once the window has elapsed, nothing but [markUnlocked] opens it again. */
    fun markActive(context: Context) = timer.touch(SecurityPrefs.getAutoLockMinutes(context))

    /** True if the app was never unlocked this process, or the configured auto-lock window has
     *  elapsed since it was last used ([SecurityPrefs.AUTO_LOCK_NEVER] never expires). */
    fun isLocked(context: Context): Boolean = timer.isExpired(SecurityPrefs.getAutoLockMinutes(context))
}

/** [LockState]'s logic without the Android dependencies, so it can be unit-tested. */
internal class InactivityTimer(private val clock: () -> Long) {
    private var lastActiveAt: Long? = null

    fun start() {
        lastActiveAt = clock()
    }

    fun touch(timeoutMinutes: Int) {
        if (!isExpired(timeoutMinutes)) start()
    }

    fun isExpired(timeoutMinutes: Int): Boolean {
        val since = lastActiveAt ?: return true
        if (timeoutMinutes == SecurityPrefs.AUTO_LOCK_NEVER) return false
        return clock() - since > timeoutMinutes * 60_000L
    }
}
