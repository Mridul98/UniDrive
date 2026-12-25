package app.unidrive.engine

import java.security.SecureRandom

/** A pool that was just created: its key, and the passphrase slot that can unlock it again. */
class CreatedPool(val master: ByteArray, val keyText: String, val devices: List<kotlinx.serialization.json.JsonObject>)

/**
 * Starts a brand-new pool on one signed-in Google account: makes a random key, locks it with the
 * person's passphrase on the drive (so any device can open the pool later with that passphrase),
 * and writes the first pool manifest. Everything stored matches what the desktop writes.
 */
object PoolCreator {
    private val COMMON = listOf("password", "qwerty", "letmein", "123456", "unidrive", "iloveyou")
    private const val SLOT_SALT_BYTES = 16
    private const val SLOT_NONCE_BYTES = 12

    /** The same rules as the desktop's `check_passphrase`. Throws with advice in plain words. */
    fun checkPassphrase(passphrase: String) {
        val advice = "Use at least ${KeySlot.MIN_LENGTH} characters. Four or five unrelated words you choose yourself work well."
        val p = KeySlot.normalise(passphrase)
        if (p.length < KeySlot.MIN_LENGTH || p.lowercase().toSet().size < 6) {
            throw InvalidInputException("That passphrase is too short or too repetitive. $advice")
        }
        if (p.all { it.isDigit() } || COMMON.any { it in p.lowercase() }) {
            throw InvalidInputException("That passphrase is too easy to guess. $advice")
        }
    }

    /**
     * [backend] is the account's UniDrive folder ([id] and [label] are its Google id and email).
     * Refuses an account that already has a pool, so a second key is never started beside it by accident.
     * With [allowExisting] (the person asked for another pool) it goes ahead, except when [passphrase]
     * already opens a pool here, since two pools sharing one passphrase could not be told apart.
     * Other pools' objects are never touched: manifests are matched by key.
     */
    fun create(
        backend: StorageBackend, id: String, label: String, creds: GoogleCredentials, folderId: String,
        passphrase: String, device: DeviceInfo?, allowExisting: Boolean = false,
        random: SecureRandom = SecureRandom(), now: Double = System.currentTimeMillis() / 1000.0,
    ): CreatedPool {
        checkPassphrase(passphrase)
        if (allowExisting) {
            if (PoolConnector.unlockWithPassphrase(backend, passphrase) != null) {
                throw InvalidInputException("That passphrase already opens a pool on $label. Choose a different one for the new pool.")
            }
        } else if (backend.listObjects(mapOf("ud_kind" to "manifest")).any()) {
            throw InvalidInputException("$label already has a UniDrive pool. Go back and open it with your passphrase or a pairing code instead of creating a new one.")
        }
        val master = ByteArray(32).also(random::nextBytes)
        val keyText = Codes.keyText(master)
        val kfp = Codes.fingerprint(master)

        val slot = KeySlot.make(
            passphrase, keyText,
            ByteArray(SLOT_SALT_BYTES).also(random::nextBytes), ByteArray(SLOT_NONCE_BYTES).also(random::nextBytes),
        )
        val slotId = backend.upload(ArraySource(slot), mapOf("ud_kind" to "keyslot", "ud_kfp" to kfp), "")
        try {
            val entry = ManifestSync.accountEntry(creds, id, label, folderId, now)
            val result = ManifestSync.reconcile(master, listOf(PoolAccount(id, label, backend)), emptyList(), device, listOf(entry), now)
            if (result.failed.isNotEmpty()) throw DriveException(0, "Couldn't save the new pool to $label. Try again.")
            return CreatedPool(master, keyText, result.devices)
        } catch (e: Exception) {
            // A half-made pool must not be left behind: the next try would find a slot for a key nobody has.
            runCatching { backend.delete(slotId) }
            throw e
        }
    }
}
