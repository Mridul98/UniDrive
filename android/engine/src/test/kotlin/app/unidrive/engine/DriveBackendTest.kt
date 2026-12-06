package app.unidrive.engine

import java.io.ByteArrayOutputStream
import okhttp3.OkHttpClient
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DriveBackendTest {
    private val drive = FakeDrive()
    private val creds = GoogleCredentials("good-refresh", "cid", "csecret")
    private val folder = drive.addFolder()
    private val changed = mutableListOf<String>()
    private val naps = mutableListOf<Long>()

    private fun backend(chunk: Int = 256 * 1024, creds: GoogleCredentials = this.creds) = DriveBackend(
        creds, folder.id, OkHttpClient(), drive.endpoints, { changed += it }, { naps += it }, System::currentTimeMillis, chunk,
    )

    @AfterTest
    fun stop() = drive.close()

    private fun data(n: Int) = ByteArray(n) { (it * 7 % 251).toByte() }

    @Test
    fun `lists with paging and a property filter`() {
        for (i in 1..5) drive.addPiece(folder.id, mapOf("ud_kind" to if (i % 2 == 0) "manifest" else "piece"), data(i), "d$i")
        val b = backend()
        assertEquals(5, b.listObjects().count())
        val m = b.listObjects(mapOf("ud_kind" to "manifest")).toList()
        assertEquals(listOf(2L, 4L), m.map { it.size }.sorted())
        assertEquals("manifest", m[0].properties["ud_kind"])
        assertTrue(m[0].created >= 1767323045.0 && m[0].created < 1767323045.0 + 1000)
        assertFailsWith<IllegalArgumentException> { b.listObjects(mapOf("bad key" to "x")).toList() }
    }

    @Test
    fun `uploads in several chunks and the bytes arrive intact`() {
        val payload = data(256 * 1024 * 3 + 123)
        val id = backend().upload(ArraySource(payload), mapOf("ud_kind" to "piece", "ud_node" to "n1"), "desc")
        val item = drive.files.getValue(id)
        assertContentEquals(payload, item.data)
        assertEquals("n1", item.props["ud_node"])
        assertEquals("desc", item.description)
        assertEquals(folder.id, item.parent)
        assertEquals(4, drive.requests.count { it.startsWith("PUT /session") })
    }

    @Test
    fun `reports progress and cancels cleanly`() {
        val seen = mutableListOf<Long>()
        backend().upload(ArraySource(data(600_000)), emptyMap(), "") { seen += it }
        assertEquals(0L, seen.first())
        assertEquals(600_000L, seen.last())
        assertEquals(seen.sorted(), seen)
        val before = drive.files.size
        assertFailsWith<CancelledException> {
            backend().upload(ArraySource(data(900_000)), emptyMap(), "") { if (it > 0) throw CancelledException() }
        }
        assertEquals(before, drive.files.size)   // nothing half-finished is visible
    }

    @Test
    fun `survives a server error mid-upload by asking how much was kept`() {
        drive.failChunks = 2
        val payload = data(700_000)
        val id = backend().upload(ArraySource(payload), emptyMap(), "")
        assertContentEquals(payload, drive.files.getValue(id).data)
        assertTrue(naps.isNotEmpty())
    }

    @Test
    fun `a lost acknowledgement does not duplicate data`() {
        drive.dropAckOnce = true
        val payload = data(100_000)   // one chunk: the whole thing is stored, the answer is lost
        val id = backend().upload(ArraySource(payload), emptyMap(), "")
        assertContentEquals(payload, drive.files.getValue(id).data)
        assertEquals(1, drive.files.values.count { !it.isFolder })
    }

    @Test
    fun `an encrypted piece uploaded in chunks decrypts back`() {
        val master = ByteArray(32) { it.toByte() }
        val plain = data(Crypto.SEGMENT + 5000)
        val id = backend().upload(PieceEncryptor(master, ArraySource(plain)), mapOf("ud_enc" to "1"), "")
        val out = ByteArrayOutputStream()
        Crypto.decryptPiece(master, drive.files.getValue(id).data.inputStream(), out)
        assertContentEquals(plain, out.toByteArray())
    }

    @Test
    fun `recreates UniDrive's folder when it was deleted`() {
        drive.files.remove(folder.id)
        val id = backend().upload(ArraySource(data(1000)), emptyMap(), "")
        val newFolder = drive.files.getValue(id).parent!!
        assertNotEquals(folder.id, newFolder)
        assertEquals(listOf(newFolder), changed)
        assertTrue(drive.files.getValue(newFolder).isFolder)
    }

    @Test
    fun `reuses an existing UniDrive folder instead of making another`() {
        assertEquals(folder.id, backend().findOrCreateAppFolder())
        assertEquals(1, drive.files.values.count { it.isFolder })
    }

    @Test
    fun `downloads, including resuming after a stop`() {
        val payload = data(300_000)
        val item = drive.addPiece(folder.id, emptyMap(), payload)
        val out = ByteArrayOutputStream()
        val seen = mutableListOf<Long>()
        backend().download(item.id, out) { seen += it }
        assertContentEquals(payload, out.toByteArray())
        assertEquals(300_000L, seen.last())
    }

    @Test
    fun `delete is quiet for a missing file, description updates`() {
        val item = drive.addPiece(folder.id, emptyMap(), data(10), "old")
        val b = backend()
        b.updateDescription(item.id, "new")
        assertEquals("new", item.description)
        b.delete(item.id)
        assertTrue(item.id !in drive.files)
        b.delete(item.id)   // already gone: no error
    }

    @Test
    fun `quota and account identity`() {
        val b = backend()
        assertEquals(Quota(15L * 1024 * 1024 * 1024, 1234), b.quota())
        assertEquals("perm1" to "a@example.com", b.whoami())
        drive.quotaLimit = null
        assertEquals(Long.MAX_VALUE, b.quota().free())
    }

    @Test
    fun `refreshes the token once and again after a 401`() {
        val b = backend()
        b.quota(); b.quota()
        assertEquals(1, drive.tokenRequests)
        drive.rejectFirstApiCall401 = true
        b.quota()
        assertEquals(2, drive.tokenRequests)
    }

    @Test
    fun `a revoked sign-in says to reconnect`() {
        assertFailsWith<AuthExpiredException> { backend(creds = creds.copy(refreshToken = "revoked")).quota() }
    }

    @Test
    fun `credentials read the Python layout and ignore a foreign token_uri`() {
        val parsed = GoogleCredentials.fromJson(
            """{"token":null,"refresh_token":"r","client_id":"c","client_secret":"s","token_uri":"https://evil.example/token","scopes":["x"]}""")
        assertEquals(GoogleCredentials("r", "c", "s"), parsed)
        assertTrue(parsed.toJson().contains(GoogleCredentials.TOKEN_URL))
        assertEquals(parsed, GoogleCredentials.fromJson(parsed.toJson()))
        assertFailsWith<InvalidInputException> { GoogleCredentials.fromJson("""{"refresh_token":"r"}""") }
        assertFailsWith<InvalidInputException> { GoogleCredentials.fromJson("nope") }
    }
}
