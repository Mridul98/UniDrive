package app.unidrive.engine

import java.io.File
import java.io.RandomAccessFile

/** Random-access, read-only bytes (a file, a content URI, a decrypting/encrypting view). */
interface ByteSource {
    val size: Long

    /** Exactly min(length, size - offset) bytes starting at [offset]. */
    fun read(offset: Long, length: Int): ByteArray
}

class ArraySource(private val data: ByteArray) : ByteSource {
    override val size: Long get() = data.size.toLong()
    override fun read(offset: Long, length: Int): ByteArray {
        val from = offset.toInt()
        return data.copyOfRange(from, minOf(data.size, from + length))
    }
}

class FileSource(private val file: File) : ByteSource, AutoCloseable {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long = raf.length()

    @Synchronized
    override fun read(offset: Long, length: Int): ByteArray {
        val want = minOf(length.toLong(), size - offset).toInt().coerceAtLeast(0)
        val buf = ByteArray(want)
        raf.seek(offset)
        raf.readFully(buf)
        return buf
    }

    override fun close() = raf.close()
}

/**
 * The ciphertext of [plain] as a seekable view, so a resumable upload can ask for any byte range
 * again after a failure. Same bytes as [Crypto.encryptPiece] for the same salt and prefix.
 */
class PieceEncryptor(
    private val master: ByteArray,
    private val plain: ByteSource,
    salt: ByteArray = ByteArray(Crypto.SALT_SIZE).also { java.security.SecureRandom().nextBytes(it) },
    prefix: ByteArray = ByteArray(Crypto.PREFIX_SIZE).also { java.security.SecureRandom().nextBytes(it) },
) : ByteSource {
    private val header = Crypto.pieceHeader(salt, prefix)
    private val prefix = prefix
    private val key = Crypto.pieceKey(master, salt)
    private val count = Crypto.segments(plain.size)
    override val size: Long = Crypto.ciphertextSize(plain.size)
    private var cached: Pair<Long, ByteArray>? = null

    @Synchronized
    private fun segment(i: Long): ByteArray {
        cached?.let { if (it.first == i) return it.second }
        val start = i * Crypto.SEGMENT
        val want = minOf(Crypto.SEGMENT.toLong(), plain.size - start).toInt()
        val data = if (want == 0) ByteArray(0) else plain.read(start, want)
        if (data.size != want) throw IntegrityException("The file changed while it was being uploaded.")
        val sealed = Crypto.aesGcmEncrypt(key, Crypto.nonce(prefix, i, i == count - 1), data, 0, data.size, header)
        cached = i to sealed
        return sealed
    }

    override fun read(offset: Long, length: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(length.toLong(), size - offset).toInt().coerceAtLeast(0))
        var pos = offset
        var left = length
        while (left > 0 && pos < size) {
            val chunk = if (pos < Crypto.HEADER) {
                header.copyOfRange(pos.toInt(), minOf(Crypto.HEADER.toLong(), pos + left).toInt())
            } else {
                val rel = pos - Crypto.HEADER
                val i = rel / (Crypto.SEGMENT + Crypto.TAG)
                val off = (rel % (Crypto.SEGMENT + Crypto.TAG)).toInt()
                val seg = segment(i)
                seg.copyOfRange(off, minOf(seg.size, off + left))
            }
            out.write(chunk)
            pos += chunk.size
            left -= chunk.size
        }
        return out.toByteArray()
    }
}
