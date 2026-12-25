package app.unidrive.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
data class ManifestAccount(
    val kind: String,
    @SerialName("external_id") val externalId: String,
    val label: String = "",
    val updated: Double = 0.0,
    val removed: Boolean = false,
    /** Google authorized-user JSON (token, refresh_token, client_id, client_secret, scopes). */
    val creds: String? = null,
    @SerialName("folder_id") val folderId: String? = null,
    val settings: JsonObject? = null,
)

@Serializable
data class ManifestDevice(
    val id: String,
    val name: String = "",
    val platform: String = "",
    @SerialName("added_at") val addedAt: Double = 0.0,
    @SerialName("last_seen") val lastSeen: Double = 0.0,
    val updated: Double = 0.0,
    val removed: Boolean = false,
)

@Serializable
data class Manifest(
    val v: Int,
    val accounts: List<ManifestAccount> = emptyList(),
    val devices: List<ManifestDevice> = emptyList(),
) {
    companion object {
        const val VERSION = 1
        const val MAX_BYTES = 1024 * 1024
        // Newer UniDrive versions may add fields: ignore what we do not know.
        private val json = Json { ignoreUnknownKeys = true }

        /** Decrypt and read a manifest piece. Throws [UnsupportedFormatException] if too new. */
        fun open(blob: ByteArray, master: ByteArray): Manifest {
            if (blob.size > MAX_BYTES + 4096) throw IntegrityException("The pool manifest is too large.")
            val plain = ByteArrayOutputStream()
            Crypto.decryptPiece(master, ByteArrayInputStream(blob), plain)
            val m = try {
                json.decodeFromString<Manifest>(String(plain.toByteArray(), Charsets.UTF_8))
            } catch (e: Exception) {
                throw IntegrityException("The pool manifest could not be read.")
            }
            if (m.v > VERSION) throw UnsupportedFormatException("This pool was updated by a newer UniDrive. Update UniDrive to open it.")
            return m
        }
    }
}
