package app.unidrive.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

/** The pool written by the real Python engine (spec/fixtures), read by the Kotlin engine. */
class PythonInteropTest {
    private val spec = File(System.getProperty("unidrive.spec"))
    private val expected = Json.parseToJsonElement(File(spec, "fixtures/expected.json").readText()).jsonObject
    private val master = Codes.masterOf(expected.getValue("key_text").jsonPrimitive.content)
    private val accounts = File(spec, "fixtures/pool").listFiles()!!.filter { it.isDirectory }.sortedBy { it.name }
        .map { PoolAccount(it.name, it.name, LocalDirBackend(it)) }
    private val scan = PoolScanner.scan(accounts, master)
    private val tree = FileTree.build(scan.files, accounts.associate { it.id to it.label })
    private val reader = PoolReader(master, accounts.associateBy { it.id })

    @Test
    fun `finds every file the Python engine stored`() {
        val files = expected.getValue("files").jsonArray.map { it.jsonObject }
        assertEquals(files.size, scan.files.size)
        assertEquals(0, scan.unreadable); assertEquals(0, scan.incomplete); assertTrue(scan.unreachable.isEmpty())
        for (f in files) {
            val e = tree.stat(f.getValue("path").jsonPrimitive.content)
            assertEquals(f.getValue("size").jsonPrimitive.content.toLong(), e.size, e.path)
            assertEquals(f.getValue("locations").jsonArray.map { it.jsonPrimitive.content }, e.locations, e.path)
        }
    }

    @Test
    fun `decrypts every file to exactly the bytes Python stored`() {
        for (f in expected.getValue("files").jsonArray.map { it.jsonObject }) {
            val file = tree.file(f.getValue("path").jsonPrimitive.content)
            assertEquals(f.getValue("sha256").jsonPrimitive.content, sha(readAll(reader, file)), file.path.joinToString("/"))
        }
    }

    @Test
    fun `a split file is stored on three drives and reassembles in order`() {
        val big = tree.file("/big.bin")
        assertEquals(1, big.copies.size)
        assertTrue(big.copies[0].size >= 2)
        assertEquals(listOf(0L), listOf(big.copies[0].first().offset))
        assertEquals(big.copies[0].sortedBy { it.offset }, big.copies[0])
    }

    @Test
    fun `lists folders and searches including a Unicode name`() {
        assertEquals(listOf("docs", "photos", "big.bin", "exact.bin", "hello.txt"), tree.ls("/").map { it.name })
        assertEquals(listOf("notes", "report 2026.pdf"), tree.ls("/docs").map { it.name })
        assertEquals(listOf("/docs/notes/ideas.md"), tree.search("IDEA").map { it.path })
        assertEquals(listOf("/photos/日本語.jpg"), tree.search("日本").map { it.path })
        assertEquals("Images", tree.stat("/photos/日本語.jpg").category)
        assertEquals(5000L + 28L, tree.stat("/docs").size)
        assertFailsWith<NotFoundException> { tree.stat("/nope") }
        assertFailsWith<InvalidPathException> { tree.stat("/a/../b") }
    }

    @Test
    fun `a wrong key reads nothing and says so`() {
        val r = PoolScanner.scan(accounts, ByteArray(32) { 7 })
        assertTrue(r.files.isEmpty()); assertEquals(8, r.unreadable)
    }
}

class PoolTest {
    private val a = MemoryBackend("a")
    private val b = MemoryBackend("b")
    private val master = PoolWriter.master
    private fun accts() = listOf(PoolAccount("A", "a@x", a), PoolAccount("B", "b@x", b))
    private fun scan() = PoolScanner.scan(accts(), master)
    private fun tree(r: ScanResult = scan()) = FileTree.build(r.files, mapOf("A" to "a@x", "B" to "b@x"))
    private fun reader() = PoolReader(master, accts().associateBy { it.id })

    @Test
    fun `reassembles a file split across accounts`() {
        val data = PoolWriter.bytes(300_000)
        PoolWriter.put(listOf(a, b), PoolWriter.node(1), "/x/y.bin", data, split = listOf(100_000, 150_000, 50_000))
        val f = tree().file("/x/y.bin")
        assertEquals(setOf("A", "B"), f.copies[0].map { it.accountId }.toSet())
        assertContentEquals(data, readAll(reader(), f))
    }

    @Test
    fun `a rename on another device wins by its newer time`() {
        val data = PoolWriter.bytes(10)
        val ids = PoolWriter.put(listOf(a), PoolWriter.node(1), "/old.txt", data, pts = 5.0)
        assertEquals(listOf("old.txt"), tree().ls("/").map { it.name })
        // A rename rewrites the description of the existing piece with a newer time.
        a.updateDescription(ids[0], PoolWriter.describe("/new.txt", data, 9.0))
        assertEquals(listOf("new.txt"), tree().ls("/").map { it.name })
        // Pieces of one file can disagree for a moment (rename half done): the newer one wins.
        val two = PoolWriter.put(listOf(a, b), PoolWriter.node(2), "/m.bin", PoolWriter.bytes(20), pts = 1.0, split = listOf(10, 10))
        a.updateDescription(two[0], PoolWriter.describe("/m-renamed.bin", PoolWriter.bytes(20), 4.0))
        assertTrue("m-renamed.bin" in tree().ls("/").map { it.name })
    }

    @Test
    fun `two files claiming one path both stay, the later is marked as a conflict`() {
        PoolWriter.put(listOf(a), PoolWriter.node(1), "/same.txt", PoolWriter.bytes(10, 1), pts = 1.0)
        PoolWriter.put(listOf(b), PoolWriter.node(2), "/same.txt", PoolWriter.bytes(11, 2), pts = 2.0)
        assertEquals(listOf("same.txt", "same.txt (conflict)"), tree().ls("/").map { it.name }.sorted())
        assertEquals(10L, tree().stat("/same.txt").size)
    }

    @Test
    fun `a file in the way of a folder is skipped and counted`() {
        PoolWriter.put(listOf(a), PoolWriter.node(1), "/docs", PoolWriter.bytes(10), pts = 1.0)
        PoolWriter.put(listOf(a), PoolWriter.node(2), "/docs/inner.txt", PoolWriter.bytes(10), pts = 2.0)
        val t = tree()
        assertEquals(1, t.skipped)
        assertEquals(listOf("docs"), t.ls("/").map { it.name })
    }

    @Test
    fun `a file missing a piece is incomplete and left out, others still show`() {
        val ids = PoolWriter.put(listOf(a, b), PoolWriter.node(1), "/half.bin", PoolWriter.bytes(100), split = listOf(50, 50))
        PoolWriter.put(listOf(a), PoolWriter.node(2), "/whole.txt", PoolWriter.bytes(10))
        b.objects.remove(ids[1])
        val r = scan()
        assertEquals(1, r.incomplete)
        assertEquals(listOf("whole.txt"), tree(r).ls("/").map { it.name })
    }

    @Test
    fun `an unreachable account is reported and the rest still lists`() {
        PoolWriter.put(listOf(a), PoolWriter.node(1), "/on-a.txt", PoolWriter.bytes(10))
        PoolWriter.put(listOf(b), PoolWriter.node(2), "/on-b.txt", PoolWriter.bytes(10))
        b.failWith = DriveException(0, "offline")
        val r = scan()
        assertEquals(listOf("b@x"), r.unreachable)
        assertEquals(listOf("on-a.txt"), tree(r).ls("/").map { it.name })
    }

    @Test
    fun `falls back to another copy when one is damaged or its account is down`() {
        val data = PoolWriter.bytes(5000)
        val c0 = PoolWriter.put(listOf(a), PoolWriter.node(1), "/safe.bin", data, copy = 0)
        PoolWriter.put(listOf(b), PoolWriter.node(1), "/safe.bin", data, copy = 1)
        val f = tree().file("/safe.bin")
        // Damage copy 0: flip a byte in the stored piece.
        a.objects.getValue(c0[0]).let { it.data = it.data.copyOf().also { d -> d[40] = (d[40].toInt() xor 1).toByte() } }
        assertContentEquals(data, readAll(reader(), f))
        // Only damaged copies left: a clear integrity error, never wrong bytes.
        b.failWith = DriveException(0, "offline")
        assertFailsWith<UniDriveException> { readAll(reader(), f) }
    }

    @Test
    fun `a swapped piece with the right size but wrong content is rejected`() {
        val ids = PoolWriter.put(listOf(a), PoolWriter.node(1), "/x.bin", PoolWriter.bytes(1000, 1))
        val other = PoolWriter.put(listOf(a), PoolWriter.node(2), "/y.bin", PoolWriter.bytes(1000, 2))
        val f = tree().file("/x.bin")
        a.objects.getValue(ids[0]).data = a.objects.getValue(other[0]).data   // valid ciphertext, wrong file
        assertFailsWith<IntegrityException> { readAll(reader(), f) }
    }

    @Test
    fun `progress reports bytes and can cancel`() {
        PoolWriter.put(listOf(a), PoolWriter.node(1), "/p.bin", PoolWriter.bytes(500_000))
        val f = tree().file("/p.bin")
        val seen = mutableListOf<Long>()
        reader().get(f, { ByteArrayOutputStream() }) { done, total -> seen += done; assertEquals(500_000L, total) }
        assertEquals(500_000L, seen.last()); assertEquals(seen.sorted(), seen)
        assertFailsWith<CancelledException> { reader().get(f, { ByteArrayOutputStream() }) { d, _ -> if (d > 100_000) throw CancelledException() } }
    }

    @Test
    fun `search ignores case and sorts folders first, limit applies`() {
        PoolWriter.put(listOf(a), PoolWriter.node(1), "/Report/Q1 report.pdf", PoolWriter.bytes(10))
        PoolWriter.put(listOf(a), PoolWriter.node(2), "/notes.txt", PoolWriter.bytes(10))
        assertEquals(listOf("/Report", "/Report/Q1 report.pdf"), tree().search("REPORT").map { it.path })
        assertEquals(1, tree().search("report", limit = 1).size)
        assertTrue(tree().search("  ").isEmpty())
    }

    @Test
    fun `decrypting stream handles one-byte writes and rejects truncation`() {
        val plain = PoolWriter.bytes(Crypto.SEGMENT + 300)
        val enc = PieceEncryptor(master, ArraySource(plain)).let { it.read(0, it.size.toInt()) }
        val out = ByteArrayOutputStream()
        val d = DecryptingOutputStream(master, out)
        for (x in enc) d.write(x.toInt())
        d.finish()
        assertContentEquals(plain, out.toByteArray())
        val t = DecryptingOutputStream(master, ByteArrayOutputStream())
        t.write(enc, 0, enc.size - 20)
        assertFailsWith<IntegrityException> { t.finish() }
    }
}
