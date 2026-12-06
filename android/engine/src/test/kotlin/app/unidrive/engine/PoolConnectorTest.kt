package app.unidrive.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import okhttp3.OkHttpClient
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PoolConnectorTest {
    private val drive = FakeDrive()
    private val folder = drive.addFolder()
    private val master = PoolWriter.master
    private val first: DriveBackend = DriveBackend(
        GoogleCredentials("good-refresh", "cid", "sec"), folder.id, OkHttpClient(), drive.endpoints, sleep = {})
    private val others = mutableMapOf<String, MemoryBackend>()   // by client id used to connect
    private val identities = mutableMapOf<MemoryBackend, String>()

    @AfterTest fun stop() = drive.close()

    private fun accountJson(id: String, label: String, refresh: String = "r-$id", removed: Boolean = false, creds: Boolean = true) =
        """{"kind":"gdrive","external_id":"$id","label":"$label","updated":1.0,"removed":$removed""" +
            (if (creds) ""","creds":"{\"refresh_token\":\"$refresh\",\"client_id\":\"cid\",\"client_secret\":\"sec\"}","folder_id":"folder$id"""" else "") + "}"

    /** Puts a manifest on the fake drive, encrypted with [key]. */
    private fun putManifest(vararg accounts: String, key: ByteArray = master, fp: String = Codes.fingerprint(key), v: Int = 1) {
        val body = """{"v":$v,"accounts":[${accounts.joinToString(",")}],"devices":[{"id":"${"d".repeat(32)}","name":"Laptop","platform":"darwin","updated":1.0,"removed":false}]}"""
        val enc = PieceEncryptor(key, ArraySource(body.toByteArray()))
        first.upload(enc, mapOf("ud_kind" to "manifest", "ud_enc" to "1", "ud_kfp" to fp), "")
    }

    private fun connect(
        identity: (MemoryBackend) -> String? = { identities[it] },
        authFor: Set<String> = emptySet(),
    ): ConnectedPool = PoolConnector.open(
        master, first, "P1", "first@x",
        identityOf = { b -> identity(b as MemoryBackend) ?: error("unknown backend") },
        connect = { creds, folderId ->
            if (creds.refreshToken in authFor) throw AuthExpiredException()
            val b = MemoryBackend(creds.refreshToken)
            others[creds.refreshToken] = b
            identities[b] = creds.refreshToken.removePrefix("r-")
            assertNotNull(folderId)
            b
        },
    )

    @Test
    fun `one signed-in account connects the whole pool`() {
        putManifest(accountJson("P1", "first@x", creds = true), accountJson("P2", "two@x"), accountJson("P3", "three@x"))
        val pool = connect()
        assertEquals(listOf("P1", "P2", "P3"), pool.accounts.map { it.id })
        assertEquals(listOf("first@x", "two@x", "three@x"), pool.accounts.map { it.label })
        assertTrue(pool.failures.isEmpty())
        assertEquals("Laptop", pool.devices.single().name)
        assertTrue(pool.accounts[0].backend === first)   // reused, not signed in twice
    }

    @Test
    fun `skips removed accounts and reports ones that cannot connect`() {
        putManifest(accountJson("P2", "two@x"), accountJson("P3", "gone@x", removed = true, creds = false),
            accountJson("P4", "four@x"), accountJson("P5", "five@x", creds = false))
        val pool = connect(authFor = setOf("r-P4"))
        assertEquals(listOf("P1", "P2"), pool.accounts.map { it.id })
        val why = pool.failures.toMap()
        assertTrue(why.getValue("four@x").contains("sign-in expired"))
        assertTrue(why.getValue("five@x").contains("No saved sign-in"))
        assertNull(why["gone@x"])
    }

    @Test
    fun `a saved sign-in for the wrong Google account is refused`() {
        putManifest(accountJson("P2", "two@x"))
        val pool = connect(identity = { "someone-else" })
        assertEquals(listOf("P1"), pool.accounts.map { it.id })
        assertTrue(pool.failures.single().second.contains("different Google account"))
    }

    @Test
    fun `explains a missing manifest, a different key and a newer format`() {
        assertTrue(assertFailsWith<NotFoundException> { connect() }.message!!.contains("Refresh"))
        val other = ByteArray(32) { 3 }
        putManifest(accountJson("P2", "two@x"), key = other)
        assertTrue(assertFailsWith<IntegrityException> { connect() }.message!!.contains("different key"))
        drive.files.values.filter { !it.isFolder }.forEach { drive.files.remove(it.id) }
        putManifest(accountJson("P2", "two@x"), v = 2)
        assertFailsWith<UnsupportedFormatException> { connect() }
    }

    @Test
    fun `uses the newest manifest when there are several`() {
        putManifest(accountJson("P2", "old@x"))
        putManifest(accountJson("P2", "new@x"))
        assertEquals(2, drive.files.values.count { !it.isFolder })
        assertEquals("new@x", connect().accounts[1].label)
    }

    @Test
    fun `unlocks with the passphrase from a key slot on the drive`() {
        val keyText = Codes.keyText(master)
        val slot = KeySlot.make("a long enough passphrase", keyText, ByteArray(16) { 1 }, ByteArray(12) { 2 }, n = 1 shl 16)
        first.upload(ArraySource(slot), mapOf("ud_kind" to "keyslot", "ud_kfp" to Codes.fingerprint(master)), "")
        assertEquals(keyText, PoolConnector.unlockWithPassphrase(first, "a long enough passphrase"))
        assertNull(PoolConnector.unlockWithPassphrase(first, "not the passphrase at all"))
    }
}
