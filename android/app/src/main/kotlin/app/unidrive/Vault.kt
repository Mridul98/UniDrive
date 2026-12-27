package app.unidrive

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

/** How this phone opens one pool: its key and the Google sign-in it reads the pool through. */
data class Saved(
    val keyText: String,
    val clientId: String,
    val clientSecret: String,
    val refreshToken: String,
    val accountId: String,
    val label: String,
    val folderId: String,
)

/** One pool this phone has opened, under the name the person gave it. [passphrase] is kept only if they asked. */
data class SavedPool(val id: String, val alias: String, val passphrase: String?, val saved: Saved)

/** Every pool on this phone, and which one is open. */
data class Pools(val active: String?, val pools: List<SavedPool>) {
    val current: SavedPool? get() = pools.firstOrNull { it.id == active } ?: pools.firstOrNull()
    fun byId(id: String): SavedPool? = pools.firstOrNull { it.id == id }

    companion object {
        val Empty = Pools(null, emptyList())
        fun newId(): String = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }
}

/** What this phone remembers between launches. Locked with a key that never leaves the Keystore. */
class Vault(context: Context) {
    private val file = File(context.filesDir, "vault.bin")

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build(),
        )
        return gen.generateKey()
    }

    private fun savedJson(s: Saved) = JSONObject()
        .put("keyText", s.keyText).put("clientId", s.clientId).put("clientSecret", s.clientSecret)
        .put("refreshToken", s.refreshToken).put("accountId", s.accountId).put("label", s.label)
        .put("folderId", s.folderId)

    private fun savedOf(o: JSONObject) = Saved(
        o.getString("keyText"), o.getString("clientId"), o.getString("clientSecret"),
        o.getString("refreshToken"), o.getString("accountId"), o.getString("label"), o.getString("folderId"),
    )

    fun save(p: Pools) {
        if (p.pools.isEmpty()) { clear(); return }
        val list = JSONArray()
        p.pools.forEach { e ->
            list.put(JSONObject().put("id", e.id).put("alias", e.alias).put("saved", savedJson(e.saved))
                .apply { if (e.passphrase != null) put("passphrase", e.passphrase) })
        }
        val json = JSONObject().put("v", 2).put("active", p.active ?: p.pools.first().id).put("pools", list).toString().toByteArray()
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        // Write next to it, then swap, so a crash mid-write never loses every pool.
        val tmp = File(file.parentFile, "vault.bin.tmp")
        tmp.writeBytes(c.iv + c.doFinal(json))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    /**
     * Every saved pool. Empty if nothing is saved, or it can no longer be read (e.g. the phone's
     * lock was reset). A file from before several pools were possible becomes a one-pool list.
     */
    fun load(): Pools = try {
        if (!file.exists()) Pools.Empty else {
            val raw = file.readBytes()
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOf(12)))
            }
            val o = JSONObject(String(c.doFinal(raw, 12, raw.size - 12)))
            if (o.has("keyText")) {
                // The old single-pool file: keep it, named after the account it signs in with.
                val s = savedOf(o)
                Pools(MIGRATED, listOf(SavedPool(MIGRATED, s.label, null, s))).also(::save)
            } else {
                val arr = o.getJSONArray("pools")
                val list = (0 until arr.length()).map { i ->
                    val e = arr.getJSONObject(i)
                    SavedPool(e.getString("id"), e.getString("alias"), e.optString("passphrase").takeIf { e.has("passphrase") }, savedOf(e.getJSONObject("saved")))
                }
                Pools(o.optString("active").takeIf { it.isNotEmpty() }, list)
            }
        }
    } catch (e: Exception) {
        Pools.Empty
    }

    fun clear() { file.delete() }

    companion object {
        private const val ALIAS = "unidrive-vault"
        /** The id given to the pool from an older version, whose per-pool settings had no id yet. */
        const val MIGRATED = "first"
    }
}
