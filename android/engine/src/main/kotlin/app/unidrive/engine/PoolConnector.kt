package app.unidrive.engine

import java.io.ByteArrayOutputStream

/** The pool as far as it could be opened on this device. */
data class ConnectedPool(
    val master: ByteArray,
    val accounts: List<PoolAccount>,
    /** Accounts in the manifest that could not be connected, with the reason in plain words. */
    val failures: List<Pair<String, String>>,
    val devices: List<ManifestDevice>,
)

/**
 * Opens a pool from one signed-in account: finds the encrypted pool manifest in UniDrive's folder
 * there, reads it with the key, and connects every other account using the sign-ins it carries.
 * This is why a phone needs one Google sign-in, however many accounts the pool has.
 */
object PoolConnector {
    /** Downloads small objects (the manifest, a key slot) into memory. */
    private fun fetch(backend: StorageBackend, id: String, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        backend.download(id, out)
        if (out.size() > max) throw IntegrityException("A stored file was larger than expected.")
        return out.toByteArray()
    }

    /**
     * [first] is the account the person signed in to (its Google id [firstId] and [firstLabel]).
     * [connect] builds a backend for another account's saved sign-in and folder.
     */
    fun open(
        master: ByteArray,
        first: StorageBackend, firstId: String, firstLabel: String,
        identityOf: (StorageBackend) -> String,
        connect: (GoogleCredentials, String?) -> StorageBackend,
        progress: (String) -> Unit = {},
    ): ConnectedPool {
        val fp = Codes.fingerprint(master)
        val refs = first.listObjects(mapOf("ud_kind" to "manifest")).toList()
        if (refs.isEmpty()) {
            throw NotFoundException("No UniDrive pool was found on this Google account. If this is your first time, go back and choose \"Create a new pool\". If your pool is on a computer, open UniDrive there and press Refresh, then try again.")
        }
        val mine = refs.filter { it.properties["ud_kfp"] == fp }.maxByOrNull { it.created }
            ?: throw IntegrityException("This account's pool was set up with a different key. Check the pairing code or passphrase.")
        progress("Reading the pool's account list…")
        val manifest = Manifest.open(fetch(first, mine.remoteId, Manifest.MAX_BYTES + 4096), master)

        val accounts = mutableListOf(PoolAccount(firstId, firstLabel, first))
        val failures = mutableListOf<Pair<String, String>>()
        for (entry in manifest.accounts) {
            if (entry.removed || entry.kind != "gdrive" || entry.externalId == firstId) continue
            val label = entry.label.ifEmpty { entry.externalId }
            progress("Connecting $label…")
            try {
                val creds = GoogleCredentials.fromJson(entry.creds ?: throw InvalidInputException("No saved sign-in for this account."))
                val backend = connect(creds, entry.folderId)
                // The saved sign-in must belong to the account the manifest says it does.
                if (identityOf(backend) != entry.externalId) throw InvalidInputException("The saved sign-in belongs to a different Google account.")
                accounts += PoolAccount(entry.externalId, label, backend)
            } catch (e: CancelledException) {
                throw e
            } catch (e: AuthExpiredException) {
                failures += label to "Its Google sign-in expired. Sign in to it again on a computer, then refresh here."
            } catch (e: UniDriveException) {
                failures += label to (e.message ?: "Could not connect.")
            }
        }
        return ConnectedPool(master, accounts, failures, manifest.devices.filter { !it.removed })
    }

    /** Opens a key slot on [backend] with the passphrase. Returns the key text, or null if none opens. */
    fun unlockWithPassphrase(backend: StorageBackend, passphrase: String): String? {
        for (slot in backend.listObjects(mapOf("ud_kind" to "keyslot"))) {
            if (slot.size > 4096) continue
            val key = KeySlot.open(fetch(backend, slot.remoteId, 4096), passphrase)
            if (key != null) return key
        }
        return null
    }
}
