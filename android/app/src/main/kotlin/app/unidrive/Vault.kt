package app.unidrive

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/** What this phone remembers between launches. Locked with a key that never leaves the Keystore. */
data class Saved(
    val keyText: String,
    val clientId: String,
    val clientSecret: String,
    val refreshToken: String,
    val accountId: String,
    val label: String,
    val folderId: String,
)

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

    fun save(s: Saved) {
        val json = JSONObject()
            .put("keyText", s.keyText).put("clientId", s.clientId).put("clientSecret", s.clientSecret)
            .put("refreshToken", s.refreshToken).put("accountId", s.accountId).put("label", s.label)
            .put("folderId", s.folderId).toString().toByteArray()
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        file.writeBytes(c.iv + c.doFinal(json))
    }

    /** Null if nothing is saved, or it can no longer be read (e.g. the phone's lock was reset). */
    fun load(): Saved? = try {
        if (!file.exists()) null else {
            val raw = file.readBytes()
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOf(12)))
            }
            val o = JSONObject(String(c.doFinal(raw, 12, raw.size - 12)))
            Saved(o.getString("keyText"), o.getString("clientId"), o.getString("clientSecret"),
                o.getString("refreshToken"), o.getString("accountId"), o.getString("label"), o.getString("folderId"))
        }
    } catch (e: Exception) {
        null
    }

    fun clear() { file.delete() }

    private companion object { const val ALIAS = "unidrive-vault" }
}
