package com.example.notepad.security

import com.example.notepad.security.PasswordHasher.fromHex
import com.example.notepad.security.PasswordHasher.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordHasherTest {

    @Test
    fun hash_isDeterministic_forTheSameSecretAndSalt() {
        val salt = PasswordHasher.randomSalt()
        assertEquals(PasswordHasher.hash("secret", salt), PasswordHasher.hash("secret", salt))
    }

    @Test
    fun matches_isTrue_forTheRightSecret() {
        val salt = PasswordHasher.randomSalt()
        val hash = PasswordHasher.hash("correct horse", salt)
        assertTrue(PasswordHasher.matches("correct horse", salt, hash))
    }

    @Test
    fun matches_isFalse_forTheWrongSecret() {
        val salt = PasswordHasher.randomSalt()
        val hash = PasswordHasher.hash("correct horse", salt)
        assertFalse(PasswordHasher.matches("wrong guess", salt, hash))
    }

    @Test
    fun hexRoundTrip_recoversTheOriginalBytes() {
        val salt = PasswordHasher.randomSalt()
        assertEquals(salt.toList(), salt.toHex().fromHex().toList())
    }

    /** Android 7 has no "PBKDF2WithHmacSHA256" and uses this one instead; a PIN, a note password
     *  or an exported file has to work the same there. Expected values from RFC 7914, section 11. */
    @Test
    fun pbkdf2WithMac_matchesThePublishedVectors_andThePlatform() {
        assertEquals(
            "55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc",
            PasswordHasher.pbkdf2WithMac("passwd", "salt".toByteArray(), 1).toHex()
        )
        assertEquals(
            "4ddcd8f60b98be21830cee5ef22701f9641a4418d04c0414aeff08876b34ab56",
            PasswordHasher.pbkdf2WithMac("Password", "NaCl".toByteArray(), 80_000).toHex()
        )
        val salt = PasswordHasher.randomSalt()
        for (secret in listOf("1234", "coração", "x".repeat(100))) {
            assertEquals(PasswordHasher.pbkdf2(secret, salt, 1000).toHex(), PasswordHasher.pbkdf2WithMac(secret, salt, 1000).toHex())
        }
        // The platform is asked for nothing here: an empty guess must be wrong, not a crash.
        assertEquals(64, PasswordHasher.pbkdf2WithMac("", salt, 1).toHex().length)
    }
}
