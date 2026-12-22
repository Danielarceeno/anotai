package com.example.notepad.security

import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Salted PBKDF2 hashing shared by [SecurityPrefs] (the app-wide PIN) and per-note passwords
 *  (see [com.example.notepad.data.Note.passwordHash]) -- same slow-by-design parameters so
 *  neither is cheaper to brute-force than the other if its storage is ever extracted. */
object PasswordHasher {
    private const val PBKDF2_ITERATIONS = 120_000
    private const val KEY_LENGTH_BITS = 256

    fun randomSalt(): ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }

    fun hash(secret: String, salt: ByteArray): String = pbkdf2(secret, salt, PBKDF2_ITERATIONS).toHex()

    /** A 256-bit PBKDF2-HMAC-SHA256 key. Android only ships that algorithm from API 26 on; 24 and
     *  25 get the same result from [pbkdf2WithMac], just slower. */
    fun pbkdf2(secret: String, salt: ByteArray, iterations: Int): ByteArray {
        // Android's own implementation throws on an empty password instead of hashing it.
        if (secret.isEmpty()) return pbkdf2WithMac(secret, salt, iterations)
        val factory = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        } catch (e: NoSuchAlgorithmException) {
            return pbkdf2WithMac(secret, salt, iterations)
        }
        return factory.generateSecret(PBEKeySpec(secret.toCharArray(), salt, iterations, KEY_LENGTH_BITS)).encoded
    }

    /** PBKDF2 (RFC 8018, 5.2) spelled out over the platform's HMAC-SHA256. A 256-bit key is
     *  exactly one HMAC output, so there is only ever block 1. */
    internal fun pbkdf2WithMac(secret: String, salt: ByteArray, iterations: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // SecretKeySpec rejects an empty key; HMAC pads keys with zeros, so one zero is the same.
        val hmacKey = if (secret.isEmpty()) ByteArray(1) else secret.toByteArray()
        mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
        mac.update(salt)
        var u = mac.doFinal(byteArrayOf(0, 0, 0, 1))
        val key = u.clone()
        repeat(iterations - 1) {
            u = mac.doFinal(u)
            for (i in key.indices) key[i] = (key[i].toInt() xor u[i].toInt()).toByte()
        }
        return key
    }

    fun matches(secret: String, salt: ByteArray, expectedHash: String): Boolean =
        expectedHash == hash(secret, salt)

    fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    fun String.fromHex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
