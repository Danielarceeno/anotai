package com.example.notepad.security

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The password-protected file format of the manual export (the Google Drive backup doesn't use
 * it). Version 1, big-endian:
 *
 *     magic "ANOTAIENC" | version (1 byte) | PBKDF2 iterations (int) | salt (16) | IV prefix (7)
 *     then chunks: AES-256-GCM of up to [CHUNK_SIZE] bytes, each followed by its 16-byte tag
 *
 * The key is PBKDF2-HMAC-SHA256 of the password (UTF-8, NFC). Chunks, rather than one GCM message
 * for the whole file, because the platform's GCM holds a message in memory until its tag has been
 * checked, and an export can contain many photos. Each chunk's IV is the random prefix, the chunk
 * number and whether it is the last one, so chunks can't be reordered, dropped or cut off
 * unnoticed; the header is authenticated along with every chunk.
 */
object EncryptedFile {

    /** The first chunk didn't decrypt: almost always a mistyped password, though damage to that
     *  part of the file looks exactly the same. */
    class WrongPasswordException : IOException("Wrong password, or the file is damaged")

    private val MAGIC = "ANOTAIENC".toByteArray()
    private const val VERSION: Byte = 1
    private const val ITERATIONS = 600_000
    /** What a file may ask for: the header is read before anything in it can be verified, and an
     *  absurd count would keep the app busy for hours. */
    private val ACCEPTED_ITERATIONS = 100_000..5_000_000
    private const val SALT_SIZE = 16
    private const val IV_PREFIX_SIZE = 7
    private const val TAG_SIZE = 16
    internal const val CHUNK_SIZE = 64 * 1024
    internal val HEADER_SIZE = MAGIC.size + 1 + 4 + SALT_SIZE + IV_PREFIX_SIZE

    /** Whether [input] starts like an encrypted file. Needs mark support; leaves the position as
     *  it was. */
    fun isEncrypted(input: InputStream): Boolean {
        input.mark(MAGIC.size)
        val start = ByteArray(MAGIC.size)
        val read = input.readUpTo(start)
        input.reset()
        return read == MAGIC.size && start.contentEquals(MAGIC)
    }

    /** Encrypts everything written to the result into [out]. Only closing it completes the file. */
    fun encrypt(out: OutputStream, password: String): OutputStream {
        val random = SecureRandom()
        val salt = ByteArray(SALT_SIZE).also(random::nextBytes)
        val ivPrefix = ByteArray(IV_PREFIX_SIZE).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_SIZE)
            .put(MAGIC).put(VERSION).putInt(ITERATIONS).put(salt).put(ivPrefix).array()
        val chunks = Chunks(Cipher.ENCRYPT_MODE, key(password, salt, ITERATIONS), header, ivPrefix)
        out.write(header)
        return EncryptingStream(out, chunks)
    }

    /** Decrypts what [encrypt] wrote. The first chunk is checked before this returns, so a wrong
     *  password throws here; anything wrong further on throws from the read that reaches it. Only
     *  a read that returns -1 proves the file complete. */
    fun decrypt(input: InputStream, password: String): InputStream {
        val header = ByteArray(HEADER_SIZE)
        DataInputStream(input).readFully(header)
        val fields = ByteBuffer.wrap(header)
        val magic = ByteArray(MAGIC.size).also { fields.get(it) }
        if (!magic.contentEquals(MAGIC) || fields.get() != VERSION) throw IOException("Unknown file format")
        val iterations = fields.getInt()
        if (iterations !in ACCEPTED_ITERATIONS) throw IOException("Iteration count out of range: $iterations")
        val salt = ByteArray(SALT_SIZE).also { fields.get(it) }
        val ivPrefix = ByteArray(IV_PREFIX_SIZE).also { fields.get(it) }
        return DecryptingStream(input, Chunks(Cipher.DECRYPT_MODE, key(password, salt, iterations), header, ivPrefix))
    }

    /** NFC, because keyboards differ in whether "\u00e7" is typed as one character or two. */
    private fun key(password: String, salt: ByteArray, iterations: Int) = SecretKeySpec(
        PasswordHasher.pbkdf2(Normalizer.normalize(password, Normalizer.Form.NFC), salt, iterations), "AES"
    )

    private class Chunks(
        private val mode: Int,
        private val key: SecretKeySpec,
        private val header: ByteArray,
        private val ivPrefix: ByteArray
    ) {
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        var count = 0
            private set

        fun next(data: ByteArray, size: Int, last: Boolean): ByteArray {
            val iv = ByteBuffer.allocate(IV_PREFIX_SIZE + 5)
                .put(ivPrefix).putInt(count).put(if (last) 1 else 0).array()
            cipher.init(mode, key, GCMParameterSpec(TAG_SIZE * 8, iv))
            cipher.updateAAD(header)
            return cipher.doFinal(data, 0, size).also { count++ }
        }
    }

    private class EncryptingStream(private val out: OutputStream, private val chunks: Chunks) : OutputStream() {
        private val buffer = ByteArray(CHUNK_SIZE)
        private var size = 0
        private var closed = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed) throw IOException("Stream closed")
            var from = off
            while (from < off + len) {
                // Only once more data arrives is a full buffer known not to be the last chunk.
                if (size == CHUNK_SIZE) flushChunk(last = false)
                val n = minOf(off + len - from, CHUNK_SIZE - size)
                b.copyInto(buffer, size, from, from + n)
                size += n
                from += n
            }
        }

        private fun flushChunk(last: Boolean) {
            out.write(chunks.next(buffer, size, last))
            size = 0
        }

        override fun close() {
            if (closed) return
            closed = true
            out.use { flushChunk(last = true) }
        }
    }

    private class DecryptingStream(private val input: InputStream, private val chunks: Chunks) : InputStream() {
        /** One byte more than a chunk: reading it is how the last chunk is recognized. */
        private val sealed = ByteArray(CHUNK_SIZE + TAG_SIZE + 1)
        private var sealedSize = 0
        private var plain = ByteArray(0)
        private var position = 0
        private var finished = false

        init {
            nextChunk()
        }

        private fun nextChunk() {
            sealedSize += input.readUpTo(sealed, sealedSize)
            val last = sealedSize < sealed.size
            val size = if (last) sealedSize else sealed.size - 1
            if (size < TAG_SIZE) throw EOFException("Encrypted file is cut off")
            plain = try {
                chunks.next(sealed, size, last)
            } catch (e: GeneralSecurityException) {
                throw if (chunks.count == 0) WrongPasswordException() else IOException("Encrypted file is damaged", e)
            }
            position = 0
            finished = last
            if (!last) {
                sealed[0] = sealed[size]
                sealedSize = 1
            }
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (position == plain.size) {
                if (finished) return -1
                nextChunk()
            }
            val n = minOf(len, plain.size - position)
            plain.copyInto(b, off, position, position + n)
            position += n
            return n
        }

        override fun close() = input.close()
    }

    /** Fills [buffer] from [from] on, stopping short only at the end of the stream. */
    private fun InputStream.readUpTo(buffer: ByteArray, from: Int = 0): Int {
        var total = 0
        while (from + total < buffer.size) {
            val n = read(buffer, from + total, buffer.size - from - total)
            if (n == -1) break
            total += n
        }
        return total
    }
}
