package app.unidrive.engine

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PoolEditorTest {
    private val a = MemoryBackend("a")
    private val b = MemoryBackend("b")
    private val c = MemoryBackend("c")
    private val master = PoolWriter.master
    private val accounts = listOf(a, b, c).map { PoolAccount(it.name, it.name, it) }
    private var now = 1_800_000_000.0
    private val editor = PoolEditor(master, accounts, reserveBytes = 0, clock = { now++ })

    private fun scan() = PoolScanner.scan(accounts, master)
    private fun tree() = FileTree.build(scan().files, accounts.associate { it.id to it.label })
    private fun read(path: String) = readAll(PoolReader(master, accounts.associateBy { it.id }), tree().file(path))

    @Test
    fun `a stored file reads back identically and lands on one drive`() {
        val data = PoolWriter.bytes(3_000_000)
        editor.put(listOf("docs", "a.bin"), ArraySource(data))
        assertContentEquals(data, read("/docs/a.bin"))
        assertEquals(1, tree().stat("/docs/a.bin").locations.size)
        assertEquals(listOf("docs"), tree().ls("/").map { it.name })
    }

    @Test
    fun `a file bigger than any one drive is split across drives and reassembles`() {
        a.capacity = 1_000_000; b.capacity = 1_500_000; c.capacity = 800_000
        val data = PoolWriter.bytes(3_000_000, seed = 9)
        editor.put(listOf("big.bin"), ArraySource(data))
        val f = tree().file("/big.bin")
        assertTrue(f.copies[0].size >= 3)
        assertContentEquals(data, read("/big.bin"))
    }

    @Test
    fun `refuses a file that does not fit anywhere and stores nothing`() {
        a.capacity = 10; b.capacity = 10; c.capacity = 10
        assertFailsWith<InsufficientSpaceException> { editor.put(listOf("x.bin"), ArraySource(PoolWriter.bytes(1000))) }
        assertTrue(listOf(a, b, c).all { it.objects.isEmpty() })
    }

    @Test
    fun `targets store a full copy on each chosen drive`() {
        val data = PoolWriter.bytes(500_000)
        editor.put(listOf("two.bin"), ArraySource(data), targets = listOf("a", "c"))
        val e = tree().stat("/two.bin")
        assertEquals(listOf("a", "c"), e.locations)
        assertEquals(2, e.copies.size)
        b.failWith = null; a.failWith = DriveException(500, "down")   // the other copy still reads
        assertContentEquals(data, read("/two.bin"))
    }

    @Test
    fun `a failed upload removes the pieces it already stored`() {
        val data = PoolWriter.bytes(500_000)
        c.failWith = DriveException(500, "down")
        assertFailsWith<DriveException> { editor.put(listOf("t.bin"), ArraySource(data), targets = listOf("a", "c")) }
        assertTrue(a.objects.isEmpty())
    }

    @Test
    fun `cancelling mid upload stops and cleans up`() {
        val data = PoolWriter.bytes(2_000_000)
        assertFailsWith<CancelledException> {
            editor.put(listOf("c.bin"), ArraySource(data), targets = listOf("a", "b")) { done, _ -> if (done > 2_100_000) throw CancelledException() }
        }
        assertTrue(a.objects.isEmpty() && b.objects.isEmpty())
    }

    @Test
    fun `overwrite replaces the file and only then drops the old pieces`() {
        editor.put(listOf("f.txt"), ArraySource(PoolWriter.bytes(1000, 1)))
        val old = tree().file("/f.txt")
        assertFailsWith<AlreadyExistsException> { editor.put(listOf("f.txt"), ArraySource(PoolWriter.bytes(10)), existing = old) }
        val data = PoolWriter.bytes(2000, 2)
        editor.put(listOf("f.txt"), ArraySource(data), existing = old, overwrite = true)
        assertContentEquals(data, read("/f.txt"))
        assertEquals(1, scan().files.size)
    }

    @Test
    fun `progress reaches the total and never goes past it`() {
        val seen = mutableListOf<Long>()
        editor.put(listOf("p.bin"), ArraySource(PoolWriter.bytes(2_500_000))) { d, t -> assertEquals(2_500_000L, t); seen += d }
        assertTrue(seen.isNotEmpty() && seen.all { it <= 2_500_000L } && seen.last() == 2_500_000L, seen.toString())
    }

    @Test
    fun `empty files are refused`() {
        assertFailsWith<InvalidPathException> { editor.put(listOf("e"), ArraySource(ByteArray(0))) }
    }

    @Test
    fun `rename keeps the content and changes the path for every device`() {
        val data = PoolWriter.bytes(300_000)
        editor.put(listOf("docs", "a.txt"), ArraySource(data), targets = listOf("a", "b"))
        editor.put(listOf("docs", "sub", "b.txt"), ArraySource(PoolWriter.bytes(100, 4)))
        editor.move(tree(), "/docs/a.txt", "/docs/renamed.txt")
        assertEquals(listOf("sub", "renamed.txt"), tree().ls("/docs").map { it.name })
        assertContentEquals(data, read("/docs/renamed.txt"))
        assertEquals(2, tree().stat("/docs/renamed.txt").copies.size)
    }

    @Test
    fun `moving a folder moves everything in it and into an existing folder`() {
        editor.put(listOf("docs", "x", "1.txt"), ArraySource(PoolWriter.bytes(100, 1)))
        editor.put(listOf("docs", "x", "deep", "2.txt"), ArraySource(PoolWriter.bytes(100, 2)))
        editor.put(listOf("keep", "k.txt"), ArraySource(PoolWriter.bytes(100, 3)))
        assertEquals("/keep/x", editor.move(tree(), "/docs/x", "/keep"))
        assertEquals(listOf("deep", "1.txt"), tree().ls("/keep/x").map { it.name })
        assertEquals("/keep/x/deep/2.txt", tree().search("2.txt").single().path)
    }

    @Test
    fun `move refuses clashes and moving a folder into itself`() {
        editor.put(listOf("a", "f.txt"), ArraySource(PoolWriter.bytes(100, 1)))
        editor.put(listOf("b.txt"), ArraySource(PoolWriter.bytes(100, 2)))
        assertFailsWith<AlreadyExistsException> { editor.move(tree(), "/b.txt", "/a/f.txt") }
        assertFailsWith<InvalidPathException> { editor.move(tree(), "/a", "/a/inner") }
        assertFailsWith<NotFoundException> { editor.move(tree(), "/nope", "/z") }
    }

    @Test
    fun `delete removes a file or a whole folder from every drive`() {
        editor.put(listOf("d", "1.txt"), ArraySource(PoolWriter.bytes(100, 1)), targets = listOf("a", "b"))
        editor.put(listOf("d", "2.txt"), ArraySource(PoolWriter.bytes(100, 2)))
        editor.put(listOf("keep.txt"), ArraySource(PoolWriter.bytes(100, 3)))
        assertEquals(2, editor.remove(tree(), "/d"))
        assertEquals(listOf("keep.txt"), tree().ls("/").map { it.name })
        assertEquals(1, listOf(a, b, c).sumOf { it.objects.size })
    }

    @Test
    fun `empty folders show in the tree and disappear into real ones`() {
        editor.put(listOf("a", "f.txt"), ArraySource(PoolWriter.bytes(100)))
        val t = FileTree.build(scan().files, accounts.associate { it.id to it.label }, listOf(listOf("empty"), listOf("a", "newer")))
        assertEquals(listOf("a", "empty"), t.ls("/").map { it.name })
        assertEquals(listOf("newer", "f.txt"), t.ls("/a").map { it.name })
        assertTrue(t.isDir("/empty"))
    }
}

/**
 * Writes a pool with the Kotlin engine into android/engine/build/interop-out, in the folder
 * format the Python engine's simulated drive uses. tests/test_kotlin_interop.py reads it back
 * with the Python engine (run Gradle first; that test skips if the folder is missing).
 */
class KotlinWritesForPythonTest {
    @Test
    fun `writes a pool the Python engine can read`() {
        val out = java.io.File(System.getProperty("unidrive.interop")).also { it.deleteRecursively(); it.mkdirs() }
        val mem = listOf("drive-a", "drive-b").map { MemoryBackend(it) }
        mem[0].capacity = 400_000; mem[1].capacity = 400_000
        val accounts = mem.map { PoolAccount(it.name, it.name, it) }
        val master = Codes.masterOf(java.util.Base64.getUrlEncoder().encodeToString(ByteArray(32) { it.toByte() }))
        var t = 1_800_000_000.0
        val editor = PoolEditor(master, accounts, reserveBytes = 0, clock = { t++ })
        val files = linkedMapOf(
            listOf("hello.txt") to "hello from the kotlin engine\n".toByteArray(),
            listOf("docs", "日本語 notes.md") to PoolWriter.bytes(5000, 3),
            listOf("big.bin") to PoolWriter.bytes(600_000, 7),          // split across both drives
            listOf("exact.bin") to PoolWriter.bytes(1 shl 20, 5),       // segment boundary, whole on one drive
        )
        mem[1].capacity = 1_500_000
        for ((p, d) in files) editor.put(p, ArraySource(d))
        // A rename, so the notes' new path is what Python must see.
        editor.move(FileTree.build(PoolScanner.scan(accounts, master).files, emptyMap()), "/hello.txt", "/greeting.txt")
        val expected = files.entries.associate { (p, d) ->
            val path = if (p == listOf("hello.txt")) "/greeting.txt" else Paths.join(p)
            path to Codes.sha256(d).joinToString("") { "%02x".format(it) } + ":" + d.size
        }
        // The pool manifest the phone writes: two accounts and the phone itself.
        val creds = GoogleCredentials("refresh-x", "client-x", "secret-x")
        ManifestSync.reconcile(master, accounts, emptyList(), DeviceInfo("0123456789abcdef0123456789abcdef", "Test phone", "android"),
            listOf(ManifestSync.accountEntry(creds, "111", "a@example.com", "folder-a", 1_800_000_000.5),
                ManifestSync.accountEntry(creds, "222", "b@example.com", "folder-b", 1_800_000_001.0)),
            now = 1_800_000_002.0)
        for (m in mem) {
            val dir = java.io.File(out, m.name).also { it.mkdirs() }
            for (o in m.objects.values) {
                java.io.File(dir, o.id).writeBytes(o.data)
                java.io.File(dir, o.id + ".meta").writeText(kotlinx.serialization.json.buildJsonObject {
                    put("properties", kotlinx.serialization.json.JsonObject(o.props.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))
                    put("description", kotlinx.serialization.json.JsonPrimitive(o.description))
                }.toString())
            }
        }
        java.io.File(out, "expected.json").writeText(kotlinx.serialization.json.JsonObject(expected.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }).toString())
    }
}

class LocationsAndUsageTest {
    private val a = MemoryBackend("a"); private val b = MemoryBackend("b"); private val c = MemoryBackend("c")
    private val master = PoolWriter.master
    private val accounts = listOf(a, b, c).map { PoolAccount(it.name, it.name, it) }
    private val editor = PoolEditor(master, accounts, reserveBytes = 0)
    private val reader = PoolReader(master, accounts.associateBy { it.id })
    private fun files() = PoolScanner.scan(accounts, master).files
    private val tmp get() = java.io.File.createTempFile("loc", ".tmp")

    @Test
    fun `set locations adds a copy, keeps one, drops the rest`() {
        val data = PoolWriter.bytes(400_000)
        editor.put(listOf("f.bin"), ArraySource(data), targets = listOf("a"))
        editor.setLocations(files().single(), listOf("a", "b"), reader, tmp)
        var f = files().single()
        assertEquals(2, f.copies.size)
        assertEquals(setOf("a", "b"), f.copies.flatten().map { it.accountId }.toSet())
        editor.setLocations(f, listOf("c"), reader, tmp)
        f = files().single()
        assertEquals(1, f.copies.size)
        assertEquals("c", f.copies[0][0].accountId)
        assertContentEquals(data, readAll(reader, f))
        assertTrue(a.objects.isEmpty() && b.objects.isEmpty())
    }

    @Test
    fun `set locations leaves everything alone if a copy cannot be made`() {
        val data = PoolWriter.bytes(300_000)
        editor.put(listOf("f.bin"), ArraySource(data), targets = listOf("a"))
        b.capacity = 10
        assertFailsWith<InsufficientSpaceException> { editor.setLocations(files().single(), listOf("b"), reader, tmp) }
        assertContentEquals(data, readAll(reader, files().single()))
    }

    @Test
    fun `usage counts files, types and files held only by one drive`() {
        editor.put(listOf("v.mp4"), ArraySource(PoolWriter.bytes(300_000, 1)), targets = listOf("a"))
        editor.put(listOf("d.pdf"), ArraySource(PoolWriter.bytes(100_000, 2)), targets = listOf("a", "b"))
        val u = Usage.compute(accounts, PoolScanner.scan(accounts, master), 0)
        assertEquals(2, u.files)
        assertEquals(listOf("Videos", "Documents"), u.byType.map { it.category })
        val da = u.drives.first { it.id == "a" }
        assertEquals(2, da.files); assertEquals(1, da.onlyHere)
        assertEquals(300_000L + 100_000L, da.unidriveBytes)
        assertEquals(1, u.drives.first { it.id == "b" }.files)
        assertEquals("/v.mp4", u.largest.first().first)
    }
}

class PausedAccountsTest {
    @Test
    fun `new files avoid a paused drive but can still be read and deleted there`() {
        val a = MemoryBackend("a"); val b = MemoryBackend("b")
        val accounts = listOf(a, b).map { PoolAccount(it.name, it.name, it) }
        var paused = setOf<String>()
        val editor = PoolEditor(PoolWriter.master, accounts, reserveBytes = 0, paused = { paused })
        editor.put(listOf("old.bin"), ArraySource(PoolWriter.bytes(1000)), targets = listOf("a"))
        paused = setOf("a")
        editor.put(listOf("new.bin"), ArraySource(PoolWriter.bytes(1000, 2)))
        assertEquals(1, a.objects.size); assertEquals(1, b.objects.size)
        assertFailsWith<InsufficientSpaceException> { editor.put(listOf("x.bin"), ArraySource(PoolWriter.bytes(10)), targets = listOf("a")) }
        val files = PoolScanner.scan(accounts, PoolWriter.master).files
        assertEquals(2, editor.delete(files))
        assertTrue(a.objects.isEmpty() && b.objects.isEmpty())
        paused = setOf("a", "b")
        assertFailsWith<InsufficientSpaceException> { editor.put(listOf("y.bin"), ArraySource(PoolWriter.bytes(10))) }
    }
}
