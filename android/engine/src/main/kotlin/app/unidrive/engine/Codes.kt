package app.unidrive.engine

import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** What a pairing code carries: the key, and optionally the Google sign-in client. */
data class Pairing(val keyText: String, val clientId: String? = null, val clientSecret: String? = null) {
    val master: ByteArray get() = Codes.masterOf(keyText)
}

/** Pairing codes (UD1-/UD2-) and key fingerprints. See spec/FORMATS.md. */
object Codes {
    private const val V1 = "UD1-"
    private const val V2 = "UD2-"
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private val bad get() = InvalidInputException("That is not a valid pairing code. Check it and try again.")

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

    fun base32Encode(raw: ByteArray): String {
        val out = StringBuilder()
        var buffer = 0
        var bits = 0
        for (b in raw) {
            buffer = (buffer shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                out.append(ALPHABET[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) out.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return out.toString()
    }

    fun base32Decode(text: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (ch in text.trimEnd('=').uppercase()) {
            val v = ALPHABET.indexOf(ch)
            if (v < 0) throw bad
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                out.write((buffer shr (bits - 8)) and 0xff)
                bits -= 8
            }
        }
        return out.toByteArray()
    }

    private fun group(raw: ByteArray) = base32Encode(raw).chunked(4).joinToString("-")

    /** The code for [master]; with a Google client it is UD2-… (checksummed). */
    fun pairingCode(master: ByteArray, client: Pair<String, String>? = null): String {
        if (client == null) return V1 + group(master)
        val extra = buildJsonObject {
            put("i", client.first)
            put("s", client.second)
        }.toString().toByteArray(Charsets.UTF_8)
        val body = master + extra
        return V2 + group(body + sha256(body).copyOf(4))
    }

    /** Reads a UD1-/UD2- code (or a raw key). Throws [InvalidInputException]. */
    fun parse(code: String): Pairing {
        val text = code.filterNot { it.isWhitespace() }
        val upper = text.uppercase()
        try {
            when {
                upper.startsWith(V1) -> {
                    val raw = base32Decode(upper.substring(V1.length).replace("-", ""))
                    return Pairing(keyText(masterOf(keyText(raw))))
                }
                upper.startsWith(V2) -> {
                    val raw = base32Decode(upper.substring(V2.length).replace("-", ""))
                    if (raw.size <= 36) throw bad
                    val body = raw.copyOf(raw.size - 4)
                    val check = raw.copyOfRange(raw.size - 4, raw.size)
                    if (body.size <= 32 || !sha256(body).copyOf(4).contentEquals(check)) throw bad
                    val extra = Json.parseToJsonElement(String(body, 32, body.size - 32, Charsets.UTF_8)).jsonObject
                    val id = (extra["i"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: throw bad
                    val secret = (extra["s"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: throw bad
                    return Pairing(keyText(body.copyOf(32)), id, secret)
                }
                else -> {
                    masterOf(text)   // a raw key
                    return Pairing(text)
                }
            }
        } catch (e: InvalidInputException) {
            throw e
        } catch (e: Exception) {
            throw bad
        }
    }
}
