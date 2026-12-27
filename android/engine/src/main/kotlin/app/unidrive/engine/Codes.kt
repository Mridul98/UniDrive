package app.unidrive.engine

import java.security.MessageDigest
import java.util.Base64

/** The key's text form (as stored inside a passphrase key slot) and its fingerprint. See spec/FORMATS.md. */
object Codes {
    private val bad get() = InvalidInputException("That key is not valid.")

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    /** The 32 key bytes inside a key's text form (URL-safe base64). */
    fun masterOf(keyText: String): ByteArray {
        val raw = try {
            Base64.getUrlDecoder().decode(keyText)
        } catch (e: IllegalArgumentException) {
            throw bad
        }
        if (raw.size != 32) throw bad
        return raw
    }

    fun keyText(master: ByteArray): String = Base64.getUrlEncoder().encodeToString(master)

    fun fingerprint(master: ByteArray): String =
        sha256("unidrive key fingerprint v1".toByteArray() + master).joinToString("") { "%02x".format(it) }.substring(0, 16)
}
