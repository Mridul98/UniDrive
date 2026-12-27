package app.unidrive.engine

import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.crypto.generators.SCrypt

/**
 * Opens the key with a passphrase: scrypt, then AES-256-GCM. A slot read back from a drive is
 * checked before use, so a planted one cannot make this phone spend lots of memory.
 */
object KeySlot {
    const val MIN_LENGTH = 14
    const val DEFAULT_N = 1 shl 18
    private val ALLOWED_N = setOf(1 shl 16, 1 shl 17, 1 shl 18)
    private const val R = 8
    private const val P = 1
    private const val MAX_BYTES = 4096

    /** What was typed, made the same whichever way the keyboard produced it. */
    fun normalise(passphrase: String): String = Normalizer.normalize(passphrase, Normalizer.Form.NFKC).trim()

    private fun wrapKey(passphrase: String, salt: ByteArray, n: Int): ByteArray =
        SCrypt.generate(passphrase.toByteArray(Charsets.UTF_8), salt, n, R, P, 32)

    private fun aad(kfp: String, n: Int) = "unidrive keyslot v1|$kfp|scrypt|$n|$R|$P".toByteArray(Charsets.US_ASCII)

    /**
     * The key text inside [raw], or null if it is not a usable slot or the passphrase is wrong.
     * [passphrase] is run through [normalise] first.
     */
    fun open(raw: ByteArray, passphrase: String): String? {
        try {
            if (raw.size > MAX_BYTES) return null
            val slot = Json.parseToJsonElement(String(raw, Charsets.UTF_8)).jsonObject
            if (slot["v"]?.jsonPrimitive?.int != 1 || slot["kdf"]?.jsonPrimitive?.content != "scrypt" ||
                slot["r"]?.jsonPrimitive?.int != R || slot["p"]?.jsonPrimitive?.int != P
            ) return null
            val n = slot["n"]!!.jsonPrimitive.int
            val kfp = slot["kfp"]!!.jsonPrimitive.content
            if (n !in ALLOWED_N || kfp.length != 16) return null // refuse settings that cost lots of memory
            val dec = Base64.getDecoder()
            val key = Crypto.aesGcmDecrypt(
                wrapKey(normalise(passphrase), dec.decode(slot["salt"]!!.jsonPrimitive.content), n),
                dec.decode(slot["nonce"]!!.jsonPrimitive.content),
                dec.decode(slot["ct"]!!.jsonPrimitive.content),
                aad(kfp, n), "Key slot",
            )
            val keyText = String(key, Charsets.US_ASCII)
            if (Codes.fingerprint(Codes.masterOf(keyText)) != kfp) return null
            return keyText
        } catch (e: Exception) {
            return null   // wrong passphrase, damaged or malformed: all look the same to the caller
        }
    }

    /** Lock [keyText] with a passphrase. Returns the slot's JSON bytes. */
    fun make(passphrase: String, keyText: String, salt: ByteArray, nonce: ByteArray, n: Int = DEFAULT_N): ByteArray {
        require(n in ALLOWED_N)
        val kfp = Codes.fingerprint(Codes.masterOf(keyText))
        val plain = keyText.toByteArray(Charsets.US_ASCII)
        val sealed = Crypto.aesGcmEncrypt(wrapKey(normalise(passphrase), salt, n), nonce, plain, 0, plain.size, aad(kfp, n))
        val enc = Base64.getEncoder()
        return ("""{"v":1,"kdf":"scrypt","n":$n,"r":$R,"p":$P,"kfp":"$kfp",""" +
            """"salt":"${enc.encodeToString(salt)}","nonce":"${enc.encodeToString(nonce)}","ct":"${enc.encodeToString(sealed)}"}""")
            .toByteArray(Charsets.UTF_8)
    }

    /**
     * Keep a copy of this pool's slot on every account in it, like the desktop does on sync.
     * Without it, an account added later holds the pool's files but not its passphrase slot,
     * so a new device signing in with that account can't open the pool. Copies the stored
     * slot as it is (no passphrase needed). Returns how many accounts got a copy.
     */
    fun replicate(master: ByteArray, accounts: List<PoolAccount>): Int {
        val kfp = Codes.fingerprint(master)
        val only = mapOf("ud_kind" to "keyslot", "ud_kfp" to kfp)
        val have = mutableMapOf<String, RemoteObject>()
        val missing = mutableListOf<PoolAccount>()
        for (a in accounts) {
            val found = try { a.backend.listObjects(only).firstOrNull() } catch (e: Exception) { continue }
            if (found != null) have[a.id] = found else missing += a
        }
        if (missing.isEmpty()) return 0
        val (fromId, obj) = have.entries.firstOrNull()?.toPair() ?: return 0
        if (obj.size > MAX_BYTES) return 0
        val raw = try {
            ByteArrayOutputStream().also { out -> accounts.first { it.id == fromId }.backend.download(obj.remoteId, out) }.toByteArray()
        } catch (e: Exception) { return 0 }
        // Only copy a well-formed slot for this very key.
        val inner = runCatching { Json.parseToJsonElement(String(raw, Charsets.UTF_8)).jsonObject["kfp"]?.jsonPrimitive?.content }.getOrNull()
        if (raw.size > MAX_BYTES || inner != kfp) return 0
        var copied = 0
        for (a in missing) {
            if (runCatching { a.backend.upload(ArraySource(raw), only, "") }.isSuccess) copied++
        }
        return copied
    }
}
