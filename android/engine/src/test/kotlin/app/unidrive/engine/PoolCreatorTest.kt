package app.unidrive.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PoolCreatorTest {
    private val creds = GoogleCredentials("refresh-1", "cid", "sec")
    private val device = DeviceInfo("a".repeat(32), "Pixel", "android")
    private val pass = "correct horse battery"

    private fun create(b: StorageBackend, passphrase: String = pass) =
        PoolCreator.create(b, "P1", "me@x.com", creds, "folder1", passphrase, device)

    @Test fun `a new pool can be opened again with its key`() {
        val b = MemoryBackend()
        val made = create(b)
        val pool = PoolConnector.open(made.master, b, "P1", "me@x.com", identityOf = { "P1" }, connect = { _, _ -> error("no other accounts") })
        assertEquals(listOf("P1"), pool.accounts.map { it.id })
        assertEquals(listOf("Pixel"), pool.devices.map { it.name })
        assertTrue(pool.failures.isEmpty())
    }

    @Test fun `the passphrase opens the pool on another device`() {
        val b = MemoryBackend()
        val made = create(b)
        assertEquals(made.keyText, PoolConnector.unlockWithPassphrase(b, pass))
        assertNull(PoolConnector.unlockWithPassphrase(b, "a different passphrase entirely"))
    }

    @Test fun `what is stored is the manifest and one passphrase slot, never the key`() {
        val b = MemoryBackend()
        val made = create(b)
        val kinds = b.objects.values.mapNotNull { it.props["ud_kind"] }.sorted()
        assertEquals(listOf("keyslot", "manifest"), kinds)
        assertTrue(b.objects.values.all { o -> !String(o.data, Charsets.ISO_8859_1).contains(made.keyText) })
        assertTrue(b.objects.values.all { it.props["ud_kfp"] == Codes.fingerprint(made.master) })
    }

    @Test fun `every pool gets its own random key`() {
        assertTrue(!create(MemoryBackend()).master.contentEquals(create(MemoryBackend()).master))
    }

    @Test fun `an account that already has a pool is refused and left untouched`() {
        val b = MemoryBackend()
        create(b)
        val before = b.objects.keys.toSet()
        val e = assertFailsWith<InvalidInputException> { create(b) }
        assertTrue("already has a UniDrive pool" in e.message!!)
        assertEquals(before, b.objects.keys.toSet())
    }

    @Test fun `weak passphrases are refused before anything is stored`() {
        for (weak in listOf("short", "aaaaaaaaaaaaaaaaaaaa", "12345678901234567890", "mypassword-is-long")) {
            val b = MemoryBackend()
            assertFailsWith<InvalidInputException>(weak) { create(b, weak) }
            assertTrue(b.objects.isEmpty())
        }
    }

    @Test fun `a failed save leaves no half-made pool behind`() {
        val inner = MemoryBackend()
        var uploads = 0
        val flaky = object : StorageBackend by inner {
            override fun upload(source: ByteSource, properties: Map<String, String>, description: String, progress: (Long) -> Unit): String {
                if (++uploads == 2) throw DriveException(500, "boom")   // the manifest, after the passphrase slot
                return inner.upload(source, properties, description, progress)
            }
        }
        assertFailsWith<DriveException> { create(flaky) }
        assertEquals(0, inner.objects.size)
    }

    @Test fun `the account entry carries the sign-in so other devices need only one`() {
        val b = MemoryBackend()
        val made = create(b)
        val ref = b.listObjects(mapOf("ud_kind" to "manifest")).single()
        val out = java.io.ByteArrayOutputStream().also { b.download(ref.remoteId, it) }.toByteArray()
        val m = Manifest.open(out, made.master)
        val a = assertNotNull(m.accounts.singleOrNull())
        assertEquals("P1", a.externalId)
        assertEquals("folder1", a.folderId)
        assertTrue(a.creds!!.contains("refresh-1"))
    }

    @Test fun `a second pool can be made on the same account and each opens with its own passphrase`() {
        val b = MemoryBackend()
        val first = create(b)
        val second = PoolCreator.create(b, "P1", "me@x.com", creds, "folder1", "another long passphrase", device, allowExisting = true)
        assertTrue(!first.master.contentEquals(second.master))
        assertEquals(first.keyText, PoolConnector.unlockWithPassphrase(b, pass))
        assertEquals(second.keyText, PoolConnector.unlockWithPassphrase(b, "another long passphrase"))
        assertEquals(2, b.listObjects(mapOf("ud_kind" to "manifest")).count())
        // The first pool still opens, with its own manifest.
        val open = PoolConnector.open(first.master, b, "P1", "me@x.com", identityOf = { "P1" }, connect = { _, _ -> error("none") })
        assertEquals(listOf("P1"), open.accounts.map { it.id })
    }

    @Test fun `a second pool cannot reuse a passphrase that already opens one`() {
        val b = MemoryBackend()
        create(b)
        val e = assertFailsWith<InvalidInputException> {
            PoolCreator.create(b, "P1", "me@x.com", creds, "folder1", pass, device, allowExisting = true)
        }
        assertTrue("already opens a pool" in e.message!!)
        assertEquals(1, b.listObjects(mapOf("ud_kind" to "manifest")).count())
    }
}
