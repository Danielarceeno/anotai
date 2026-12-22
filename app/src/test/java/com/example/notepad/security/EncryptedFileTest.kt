package com.example.notepad.security

import com.example.notepad.security.PasswordHasher.fromHex
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The password-protected export file: it must open with the right password on any device, and
 *  never pass for a complete file with the wrong one or after any damage. */
class EncryptedFileTest {

    private val chunk = EncryptedFile.CHUNK_SIZE
    private val sealedChunk = chunk + 16

    private fun data(size: Int) = ByteArray(size) { (it * 31 + it / 251).toByte() }

    private fun encrypt(data: ByteArray, password: String = PASSWORD): ByteArray =
        ByteArrayOutputStream().also { out -> EncryptedFile.encrypt(out, password).use { it.write(data) } }.toByteArray()

    private fun decrypt(file: ByteArray, password: String = PASSWORD): ByteArray =
        EncryptedFile.decrypt(ByteArrayInputStream(file), password).use { it.readBytes() }

    @Test
    fun `contents of any size come back`() {
        // Around the chunk boundary, where "is this the last chunk?" could go wrong.
        for (size in listOf(0, 1, chunk - 1, chunk, chunk + 1, 2 * chunk, 3 * chunk + 7)) {
            assertArrayEquals("size $size", data(size), decrypt(encrypt(data(size))))
        }
    }

    @Test
    fun `small writes and single-byte reads give the same result`() {
        val data = data(chunk + 100)
        val out = ByteArrayOutputStream()
        EncryptedFile.encrypt(out, PASSWORD).use { stream ->
            data.take(50).forEach { stream.write(it.toInt()) }
            data.drop(50).chunked(777).forEach { stream.write(it.toByteArray()) }
        }
        val input = EncryptedFile.decrypt(ByteArrayInputStream(out.toByteArray()), PASSWORD)
        assertArrayEquals(data, generateSequence { input.read().takeIf { it != -1 }?.toByte() }.toList().toByteArray())
    }

    @Test
    fun `a wrong password is reported before anything is returned`() {
        val file = encrypt(data(10))
        for (wrong in listOf("", "Password 1", "password 1 ")) {
            assertThrows(EncryptedFile.WrongPasswordException::class.java) {
                EncryptedFile.decrypt(ByteArrayInputStream(file), wrong)
            }
        }
    }

    @Test
    fun `the text is not in the file, and two exports never look alike`() {
        val secret = "my very secret note".toByteArray()
        val first = encrypt(secret)
        assertFalse(String(first, Charsets.ISO_8859_1).contains("secret"))
        assertFalse(first.contentEquals(encrypt(secret)))
    }

    @Test
    fun `a file cut off anywhere is rejected`() {
        val file = encrypt(data(2 * chunk + 10))
        val cuts = listOf(
            0, 5, EncryptedFile.HEADER_SIZE, EncryptedFile.HEADER_SIZE + 8,
            // Exactly after a whole chunk: every tag that is left still matches.
            EncryptedFile.HEADER_SIZE + sealedChunk, EncryptedFile.HEADER_SIZE + 2 * sealedChunk,
            file.size - 1
        )
        for (cut in cuts) assertThrows("cut at $cut", IOException::class.java) { decrypt(file.copyOf(cut)) }
    }

    @Test
    fun `any changed, swapped or added byte is rejected`() {
        val file = encrypt(data(2 * chunk + 10))
        val salt = EncryptedFile.HEADER_SIZE - 10
        val positions = listOf(salt, EncryptedFile.HEADER_SIZE - 1, EncryptedFile.HEADER_SIZE, EncryptedFile.HEADER_SIZE + sealedChunk + 3, file.size - 1)
        for (position in positions) {
            val damaged = file.clone().also { it[position] = (it[position] + 1).toByte() }
            assertThrows("byte $position", IOException::class.java) { decrypt(damaged) }
        }
        assertThrows("added", IOException::class.java) { decrypt(file + 0.toByte()) }

        val header = file.copyOf(EncryptedFile.HEADER_SIZE)
        val chunks = file.drop(EncryptedFile.HEADER_SIZE).chunked(sealedChunk) { it.toByteArray() }
        assertThrows("swapped", IOException::class.java) { decrypt(header + chunks[1] + chunks[0] + chunks[2]) }
    }

    @Test
    fun `damage past the first chunk isn't blamed on the password`() {
        val file = encrypt(data(chunk + 10))
        file[file.size - 1]++
        val error = assertThrows(IOException::class.java) { decrypt(file) }
        assertFalse(error is EncryptedFile.WrongPasswordException)
    }

    @Test
    fun `an unknown version or an absurd iteration count is refused without trying it`() {
        val file = encrypt(data(10))
        val futureVersion = file.clone().also { it[9] = 2 }
        assertThrows(IOException::class.java) { decrypt(futureVersion) }
        for (iterations in listOf(Int.MAX_VALUE, 0, -1, 1)) {
            val tampered = file.clone().also { ByteBuffer.wrap(it).putInt(10, iterations) }
            val error = assertThrows(IOException::class.java) { decrypt(tampered) }
            assertFalse("$iterations was tried", error is EncryptedFile.WrongPasswordException)
        }
    }

    /** Made by a separate implementation of the format documented in [EncryptedFile]: files
     *  exported today have to open in every future version. */
    @Test
    fun `a version 1 file made elsewhere opens, however the accents were typed`() {
        val file = VERSION_1_FILE.fromHex()
        assertEquals("[olá]", decrypt(file, "cora\u00e7\u00e3o 123").decodeToString())
        assertEquals("[olá]", decrypt(file, "corac\u0327a\u0303o 123").decodeToString())
    }

    @Test
    fun `plain exports are not mistaken for encrypted ones, and nothing is consumed`() {
        for (plain in listOf("[\n]", "", "{\"notes\":[]}", "ANOTAI")) {
            val input = ByteArrayInputStream(plain.toByteArray())
            assertFalse(EncryptedFile.isEncrypted(input))
            assertEquals(plain, input.readBytes().decodeToString())
        }
        assertTrue(EncryptedFile.isEncrypted(ByteArrayInputStream(encrypt(data(1)))))
    }

    private companion object {
        const val PASSWORD = "password 1"
        const val VERSION_1_FILE = "414e4f544149454e4301000927c0000102030405060708090a0b0c0d0e0f6465666768696a25e0bc18d5513d9af285d6c93ce7b74ea39a452e47aa"
    }
}
