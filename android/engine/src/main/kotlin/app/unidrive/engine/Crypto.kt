package app.unidrive.engine

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encryption of stored pieces and metadata. Byte-for-byte the same format as the Python engine
 * (see spec/FORMATS.md and spec/vectors/). Pieces are streamed in 1 MiB segments, so a
 * multi-gigabyte file never has to fit in memory.
 */
object Crypto {
    private val MAGIC = byteArrayOf('U'.code.toByte(), 'D'.code.toByte(), 'E'.code.toByte(), '1'.code.toByte())
    const val SEGMENT = 1024 * 1024
    const val TAG = 16
    const val SALT_SIZE = 16
    const val PREFIX_SIZE = 7
    const val HEADER = 4 + SALT_SIZE + PREFIX_SIZE
    private const val TEXT_PREFIX = "ude1:"
    private val random = SecureRandom()

    // ---------------------------------------------------------------- key derivation

    /** HKDF-SHA256 (RFC 5869). A null or empty salt means a string of zero bytes. */
    fun hkdf(secret: ByteArray, salt: ByteArray?, info: ByteArray, length: Int = 32): ByteArray {
        require(length in 1..32) { "only one HKDF block is needed" }
        val key = if (salt == null || salt.isEmpty()) ByteArray(32) else salt
        val prk = hmac(key, secret)
        return hmac(prk, info + byteArrayOf(1)).copyOf(length)
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    internal fun pieceKey(master: ByteArray, salt: ByteArray) =
        hkdf(master, salt, "unidrive piece v1".toByteArray())

    // ---------------------------------------------------------------- AES-GCM

    fun aesGcmEncrypt(key: ByteArray, nonce: ByteArray, plain: ByteArray, off: Int, len: Int, aad: ByteArray?): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        if (aad != null) c.updateAAD(aad)
        return c.doFinal(plain, off, len)
    }

    /** Throws [IntegrityException] if authentication fails. */
    fun aesGcmDecrypt(key: ByteArray, nonce: ByteArray, sealed: ByteArray, aad: ByteArray?, what: String): ByteArray {
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            if (aad != null) c.updateAAD(aad)
            return c.doFinal(sealed)
        } catch (e: GeneralSecurityException) {
            throw IntegrityException("$what failed its integrity check.")
        }
    }

    // ---------------------------------------------------------------- pieces

    internal fun pieceHeader(salt: ByteArray, prefix: ByteArray): ByteArray = MAGIC + salt + prefix

    /** Reads until [len] bytes or the end of the stream; returns how many were read. */
    private fun readFully(input: InputStream, buf: ByteArray, off: Int, len: Int): Int {
        var got = 0
        while (got < len) {
            val n = input.read(buf, off + got, len - got)
            if (n < 0) break
            got += n
        }
        return got
    }

    fun segments(length: Long): Long = maxOf(1L, (length + SEGMENT - 1) / SEGMENT)

    fun ciphertextSize(length: Long): Long = HEADER + length + segments(length) * TAG

    internal fun nonce(prefix: ByteArray, index: Long, last: Boolean): ByteArray {
        val n = ByteArray(12)
        System.arraycopy(prefix, 0, n, 0, PREFIX_SIZE)
        for (i in 0 until 4) n[PREFIX_SIZE + i] = (index ushr (8 * (3 - i))).toByte()
        n[11] = if (last) 1 else 0
        return n
    }

    /**
     * Encrypts exactly [length] bytes of [input] into [output]. [salt] and [prefix] are random
     * unless a test passes fixed values.
     */
    fun encryptPiece(
        master: ByteArray, input: InputStream, length: Long, output: OutputStream,
        salt: ByteArray = ByteArray(SALT_SIZE).also { random.nextBytes(it) },
        prefix: ByteArray = ByteArray(PREFIX_SIZE).also { random.nextBytes(it) },
    ) {
        require(salt.size == SALT_SIZE && prefix.size == PREFIX_SIZE)
        val header = MAGIC + salt + prefix
        val key = pieceKey(master, salt)
        output.write(header)
        val count = segments(length)
        val buf = ByteArray(SEGMENT)
        for (i in 0 until count) {
            val want = minOf(SEGMENT.toLong(), length - i * SEGMENT).toInt()
            var got = 0
            while (got < want) {
                val n = input.read(buf, got, want - got)
                if (n < 0) throw IntegrityException("The file changed while it was being uploaded.")
                got += n
            }
            output.write(aesGcmEncrypt(key, nonce(prefix, i, i == count - 1), buf, 0, want, header))
        }
    }

    /**
     * Decrypts a piece from [input] into [output], verifying every segment. Throws
     * [IntegrityException] for a wrong key, damage, reordering or truncation. Note that plaintext
     * of earlier segments may already have been written when a later one fails: callers write to
     * a temporary file and only keep it after this returns.
     */
    fun decryptPiece(master: ByteArray, input: InputStream, output: OutputStream) {
        val header = ByteArray(HEADER)
        if (readFully(input, header, 0, HEADER) < HEADER) throw IntegrityException("A stored piece is incomplete.")
        if (!header.copyOf(4).contentEquals(MAGIC)) {
            throw IntegrityException("A stored piece isn't in UniDrive's encrypted format.")
        }
        val prefix = header.copyOfRange(4 + SALT_SIZE, HEADER)
        val key = pieceKey(master, header.copyOfRange(4, 4 + SALT_SIZE))
        val full = SEGMENT + TAG
        // Hold one segment back: only the end of the stream tells us which one is the last.
        var pending = ByteArray(full)
        var pendingLen = readFully(input, pending, 0, full)
        var index = 0L
        while (true) {
            val next = ByteArray(full)
            val nextLen = if (pendingLen == full) readFully(input, next, 0, full) else 0
            val last = nextLen == 0
            if (pendingLen < TAG) throw IntegrityException("A stored piece is incomplete.")
            val sealed = if (pendingLen == full) pending else pending.copyOf(pendingLen)
            output.write(aesGcmDecrypt(key, nonce(prefix, index, last), sealed, header, "A stored piece"))
            if (last) return
            pending = next
            pendingLen = nextLen
            index++
        }
    }

    // ---------------------------------------------------------------- streaming decrypt

    // (see DecryptingOutputStream below)

    // ---------------------------------------------------------------- short text

    private fun textKey(master: ByteArray) = hkdf(master, null, "unidrive metadata v1".toByteArray())

    fun encryptText(master: ByteArray, text: String, nonce: ByteArray = ByteArray(12).also { random.nextBytes(it) }): String {
        val plain = text.toByteArray(Charsets.UTF_8)
        val sealed = aesGcmEncrypt(textKey(master), nonce, plain, 0, plain.size, null)
        return TEXT_PREFIX + Base64.getUrlEncoder().encodeToString(nonce + sealed)
    }

    /** Values without the prefix are legacy plain text and are returned unchanged. */
    fun decryptText(master: ByteArray, value: String): String {
        if (!value.startsWith(TEXT_PREFIX)) return value
        val raw = try {
            Base64.getUrlDecoder().decode(value.substring(TEXT_PREFIX.length))
        } catch (e: IllegalArgumentException) {
            throw IntegrityException("Stored metadata failed its integrity check.")
        }
        if (raw.size < 12 + TAG) throw IntegrityException("Stored metadata failed its integrity check.")
        val plain = aesGcmDecrypt(textKey(master), raw.copyOf(12), raw.copyOfRange(12, raw.size), null, "Stored metadata")
        return String(plain, Charsets.UTF_8)
    }
}


/**
 * Accepts ciphertext through write() and passes verified plaintext to [out]. Call [finish] at the
 * end: it authenticates the last segment, so a truncated piece is rejected, not accepted.
 */
class DecryptingOutputStream(private val master: ByteArray, private val out: OutputStream) : OutputStream() {
    private val buf = ByteArrayOutputStream()
    private var key: ByteArray? = null
    private var header = ByteArray(0)
    private var index = 0L
    private var pending = ByteArray(0)

    override fun write(b: Int) { write(byteArrayOf(b.toByte()), 0, 1) }

    override fun write(b: ByteArray, off: Int, len: Int) {
        buf.write(b, off, len)
        drain()
    }

    private fun drain() {
        var data = buf.toByteArray()
        var pos = 0
        if (key == null) {
            if (data.size < Crypto.HEADER) return
            header = data.copyOf(Crypto.HEADER)
            if (!header.copyOf(4).contentEquals(byteArrayOf(85, 68, 69, 49))) {
                throw IntegrityException("A stored piece isn't in UniDrive's encrypted format.")
            }
            key = Crypto.pieceKey(master, header.copyOfRange(4, 4 + Crypto.SALT_SIZE))
            pos = Crypto.HEADER
        }
        val full = Crypto.SEGMENT + Crypto.TAG
        // Keep at least one full segment: only the end of the stream tells which one is last.
        while (data.size - pos > full) {
            open(false, data.copyOfRange(pos, pos + full))
            pos += full
        }
        buf.reset()
        buf.write(data, pos, data.size - pos)
    }

    private fun open(last: Boolean, sealed: ByteArray) {
        val prefix = header.copyOfRange(4 + Crypto.SALT_SIZE, Crypto.HEADER)
        out.write(Crypto.aesGcmDecrypt(key!!, Crypto.nonce(prefix, index, last), sealed, header, "A stored piece"))
        index++
    }

    fun finish() {
        val rest = buf.toByteArray()
        if (key == null || rest.size < Crypto.TAG) throw IntegrityException("A stored piece is incomplete.")
        open(true, rest)
        buf.reset()
    }
}
