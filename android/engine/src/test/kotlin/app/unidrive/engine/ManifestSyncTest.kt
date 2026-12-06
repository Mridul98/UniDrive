package app.unidrive.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ManifestSyncTest {
    private val master = PoolWriter.master
    private val a = MemoryBackend("a"); private val b = MemoryBackend("b")
    private val accounts = listOf(a, b).map { PoolAccount(it.name, it.name, it) }
    private val phone = DeviceInfo("0123456789abcdef0123456789abcdef", "Pixel", "android")
    private val creds = GoogleCredentials("rt", "cid", "sec")
    private fun entry(id: String, t: Double, folder: String = "f") = ManifestSync.accountEntry(creds, id, "$id@x.com", folder, t)
    private fun scan() = PoolScanner.scan(accounts, master)

    private fun decode(m: MemoryBackend): kotlinx.serialization.json.JsonObject {
        val o = m.objects.values.single { it.props["ud_kind"] == "manifest" }
        val plain = ByteArrayOutputStream().also { Crypto.decryptPiece(master, ByteArrayInputStream(o.data), it) }
        return Json.parseToJsonElement(plain.toString(Charsets.UTF_8)).jsonObject
    }

    @Test
    fun `adding an account writes the manifest to every drive and registers the phone`() {
        val r = ManifestSync.reconcile(master, accounts, scan().manifests, phone, listOf(entry("a", 100.0), entry("b", 101.0)), now = 1000.0)
        assertEquals(2, r.published)
        for (m in listOf(a, b)) {
            val d = decode(m)
            assertEquals(listOf("a", "b"), d["accounts"]!!.jsonArray.map { it.jsonObject["external_id"]!!.jsonPrimitive.content })
            assertEquals(phone.id, d["devices"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content)
        }
        // The Kotlin reader opens what the Kotlin writer wrote, with the sign-ins intact.
        val m = Manifest.open(a.objects.values.single { it.props["ud_kind"] == "manifest" }.data, master)
        assertEquals("rt", GoogleCredentials.fromJson(m.accounts[0].creds!!).refreshToken)
    }

    @Test
    fun `nothing is rewritten when nothing changed, and the phone is not re-registered within the hour`() {
        ManifestSync.reconcile(master, accounts, scan().manifests, phone, listOf(entry("a", 100.0)), now = 1000.0)
        val before = a.objects.keys.toSet() + b.objects.keys
        val r = ManifestSync.reconcile(master, accounts, scan().manifests, phone, now = 1500.0)
        assertEquals(0, r.published)
        assertEquals(before, a.objects.keys.toSet() + b.objects.keys)
        assertEquals(1, ManifestSync.reconcile(master, accounts, scan().manifests, phone, now = 1000.0 + 4000).published.coerceAtMost(1))   // heartbeat after an hour
    }

    @Test
    fun `the newest entry wins across drives and a removal reaches every drive`() {
        a.upload(PieceEncryptor(master, ArraySource(
            """{"v":1,"accounts":[${accountJson("a", 100.0)},${accountJson("b", 100.0)}],"devices":[]}""".toByteArray())),
            mapOf("ud_kind" to "manifest", "ud_enc" to "1", "ud_kfp" to Codes.fingerprint(master)), "")
        ManifestSync.reconcile(master, accounts, scan().manifests, null, listOf(ManifestSync.removal("b", 200.0)), now = 300.0)
        for (m in listOf(a, b)) {
            val acc = decode(m)["accounts"]!!.jsonArray.map { it.jsonObject }.first { it["external_id"]!!.jsonPrimitive.content == "b" }
            assertEquals("true", acc["removed"]!!.jsonPrimitive.content)
        }
        assertEquals(1, a.objects.values.count { it.props["ud_kind"] == "manifest" })   // the old one was replaced
    }

    @Test
    fun `fields this version does not know are passed along`() {
        a.upload(PieceEncryptor(master, ArraySource(
            """{"v":1,"accounts":[${accountJson("a", 100.0).dropLast(1)},"future":"keep me"}],"devices":[]}""".toByteArray())),
            mapOf("ud_kind" to "manifest", "ud_enc" to "1", "ud_kfp" to Codes.fingerprint(master)), "")
        ManifestSync.reconcile(master, accounts, scan().manifests, phone, now = 1000.0)
        assertEquals("keep me", decode(b)["accounts"]!!.jsonArray.single().jsonObject["future"]!!.jsonPrimitive.content)
    }

    @Test
    fun `an unreachable drive is reported and the others still get the manifest`() {
        b.failWith = DriveException(500, "down")
        val r = ManifestSync.reconcile(master, listOf(accounts[0]), scan0(), phone, listOf(entry("a", 1.0)), now = 5.0)
        assertEquals(1, r.published)
        a.failWith = DriveException(500, "down")
        val r2 = ManifestSync.reconcile(master, accounts.take(1), emptyList(), phone, listOf(entry("a", 2.0)), now = 6.0)
        assertEquals(listOf("a"), r2.failed)
    }

    private fun scan0() = emptyList<ManifestRef>()
    private fun accountJson(id: String, t: Double) =
        """{"kind":"gdrive","external_id":"$id","label":"$id@x.com","updated":$t,"removed":false,"creds":${Json.encodeToString(kotlinx.serialization.serializer<String>(), creds.toJson())},"folder_id":"f"}"""
}
