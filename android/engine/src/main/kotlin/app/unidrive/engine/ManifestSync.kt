package app.unidrive.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** This device's line in the pool's list of computers. */
data class DeviceInfo(val id: String, val name: String, val platform: String)

/**
 * Keeps the pool manifest in step across devices: reads the one on every drive, merges them (the
 * newest entry for each account or computer wins, removals included), applies this device's
 * changes, and writes the result back to every drive that differs. It works on the raw JSON so a
 * field a newer UniDrive adds is passed along untouched. Port of reconcile() in manifest.py.
 */
object ManifestSync {
    const val HEARTBEAT_SECONDS = 3600.0
    private val EXT = Regex("^[\\w.@+:-]{1,128}$")
    private val DEVICE_ID = Regex("^[0-9a-f]{32}$")
    private val json = Json

    /** Number as plain digits, so Python and Kotlin print the same timestamps. */
    @OptIn(ExperimentalSerializationApi::class)
    private fun num(d: Double): JsonElement = JsonUnquotedLiteral(BigDecimal(d.toString()).toPlainString())

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.number(k: String) = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
    private fun JsonObject.flag(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true

    /** The same checks as the desktop: only well-formed Google entries are trusted. */
    private fun validAccount(o: JsonObject): Boolean {
        if (o.str("kind") == null || o.str("label") == null) return false
        val ext = o.str("external_id") ?: return false
        if (o.str("kind") != "gdrive" || !EXT.matches(ext) || o.number("updated") == null) return false
        if (o.flag("removed")) return true
        return (o.str("creds")?.length ?: return false) < 20000 && o.str("folder_id") != null
    }

    private fun validDevice(o: JsonObject): Boolean =
        o.str("id")?.let { DEVICE_ID.matches(it) } == true && (o.str("name")?.length ?: 99) <= 80 &&
            (o.str("platform")?.length ?: 99) <= 20 && listOf("added_at", "last_seen", "updated").all { o.number(it) != null }

    /** An account line, for adding an account or replacing its sign-in. */
    fun accountEntry(creds: GoogleCredentials, externalId: String, label: String, folderId: String, now: Double): JsonObject =
        buildJsonObject {
            put("kind", "gdrive"); put("external_id", externalId); put("label", label)
            put("updated", num(now)); put("removed", false)
            put("creds", creds.toJson()); put("folder_id", folderId)
        }

    /** A line saying the account was disconnected on purpose, so other devices follow. */
    fun removal(externalId: String, now: Double): JsonObject = buildJsonObject {
        put("kind", "gdrive"); put("external_id", externalId); put("label", ""); put("updated", num(now)); put("removed", true)
    }

    private class Remote(val accounts: Map<String, JsonObject>, val devices: Map<String, JsonObject>)

    private fun read(backend: StorageBackend, ref: ManifestRef, master: ByteArray): Remote? {
        if (ref.size > Manifest.MAX_BYTES + 4096) return null
        return try {
            val blob = ByteArrayOutputStream().also { backend.download(ref.remoteId, it) }.toByteArray()
            val plain = ByteArrayOutputStream().also { Crypto.decryptPiece(master, ByteArrayInputStream(blob), it) }
            val o = json.parseToJsonElement(String(plain.toByteArray(), Charsets.UTF_8)).jsonObject
            if (o["v"]?.jsonPrimitive?.content != "1") return null
            Remote(
                (o["accounts"] as? JsonArray ?: return null).mapNotNull { it as? JsonObject }.filter(::validAccount).associateBy { it.str("external_id")!! },
                (o["devices"] as? JsonArray ?: JsonArray(emptyList())).mapNotNull { it as? JsonObject }.filter(::validDevice).associateBy { it.str("id")!! },
            )
        } catch (e: CancelledException) { throw e
        } catch (e: Exception) { null }
    }

    /** Re-reads every number as a double and prints it one way, so equal manifests compare equal. */
    private fun canon(o: JsonObject): JsonObject = JsonObject(o.mapValues { (k, v) ->
        if (k in setOf("updated", "added_at", "last_seen") && v is JsonPrimitive && !v.isString) v.doubleOrNull?.let(::num) ?: v else v
    })

    class Result(val published: Int, val failed: List<String>, val devices: List<JsonObject>)

    /**
     * [accounts] are the drives that can be written to now. [manifests] are the manifest objects
     * found on them (from the scan). [changes] are account lines to add or replace; [me] makes
     * sure this device is listed and its "last seen" time is fresh.
     */
    fun reconcile(
        master: ByteArray, accounts: List<PoolAccount>, manifests: List<ManifestRef>,
        me: DeviceInfo?, changes: List<JsonObject> = emptyList(), now: Double = System.currentTimeMillis() / 1000.0,
    ): Result {
        val kfp = Codes.fingerprint(master)
        val byId = accounts.associateBy { it.id }
        val mine = manifests.filter { it.keyFingerprint == kfp && it.accountId in byId }   // other keys are left alone
        val remote = mine.associate { it.remoteId to read(byId.getValue(it.accountId).backend, it, master) }
        val perAccount = mine.groupBy { it.accountId }

        val mergedAccounts = LinkedHashMap<String, JsonObject>()
        val mergedDevices = LinkedHashMap<String, JsonObject>()
        for (r in remote.values.filterNotNull()) {
            for ((k, e) in r.accounts) if (k !in mergedAccounts || e.number("updated")!! > mergedAccounts.getValue(k).number("updated")!!) mergedAccounts[k] = e
            for ((k, e) in r.devices) if (k !in mergedDevices || e.number("updated")!! > mergedDevices.getValue(k).number("updated")!!) mergedDevices[k] = e
        }
        for (c in changes) {
            val k = c.str("external_id")!!
            if (k !in mergedAccounts || c.number("updated")!! >= mergedAccounts.getValue(k).number("updated")!!) mergedAccounts[k] = c
        }
        if (me != null) {
            val old = mergedDevices[me.id]
            // A computer removed from the list stays removed; otherwise refresh it about once an hour.
            if (old == null) {
                mergedDevices[me.id] = buildJsonObject {
                    put("id", me.id); put("name", me.name.take(60)); put("platform", me.platform.take(20))
                    put("added_at", num(now)); put("last_seen", num(now)); put("updated", num(now)); put("removed", false)
                }
            } else if (!old.flag("removed") && now - (old.number("last_seen") ?: 0.0) > HEARTBEAT_SECONDS) {
                mergedDevices[me.id] = JsonObject(old + mapOf("last_seen" to num(now), "updated" to num(now)))
            }
        }

        val wantA = mergedAccounts.values.map(::canon).sortedBy { it.str("external_id") }
        val wantD = mergedDevices.values.map(::canon).sortedBy { it.str("id") }
        val body = buildJsonObject {
            put("v", 1); put("accounts", JsonArray(wantA)); put("devices", JsonArray(wantD))
        }.toString().toByteArray(Charsets.UTF_8)
        if (body.size > Manifest.MAX_BYTES) throw IntegrityException("The pool manifest is too large.")

        var published = 0
        val failed = mutableListOf<String>()
        for (a in accounts) {
            val have = perAccount[a.id].orEmpty()
            val current = have.singleOrNull()?.let { remote[it.remoteId] }
            if (current != null &&
                current.accounts.values.map(::canon).sortedBy { it.str("external_id") } == wantA &&
                current.devices.values.map(::canon).sortedBy { it.str("id") } == wantD) continue
            try {
                a.backend.upload(PieceEncryptor(master, ArraySource(body)), mapOf("ud_kind" to "manifest", "ud_enc" to "1", "ud_kfp" to kfp), "")
                for (old in have) runCatching { a.backend.delete(old.remoteId) }   // only after the new one is stored
                published++
            } catch (e: CancelledException) { throw e
            } catch (e: UniDriveException) { failed += a.label }
        }
        return Result(published, failed, wantD)
    }
}
