package app.unidrive.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun str(o: kotlinx.serialization.json.JsonObject, k: String) = o.getValue(k).jsonPrimitive.content

class PieceTest {
    private val v = Vectors.load("piece.json")
    private val master = Vectors.hex(str(v, "master_key"))
    private val cases get() = v.getValue("cases").jsonArray.map { it.jsonObject }

    private fun encrypt(plain: ByteArray, salt: ByteArray, prefix: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        Crypto.encryptPiece(master, ByteArrayInputStream(plain), plain.size.toLong(), out, salt, prefix)
        return out.toByteArray()
    }

    private fun decrypt(blob: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        Crypto.decryptPiece(master, ByteArrayInputStream(blob), out)
        return out.toByteArray()
    }

    @Test
    fun `encrypting reproduces the Python bytes exactly`() {
        for (c in cases) {
            val plain = Vectors.pattern(c.getValue("plaintext_length").jsonPrimitive.int)
            val blob = encrypt(plain, Vectors.hex(str(c, "salt")), Vectors.hex(str(c, "nonce_prefix")))
            assertEquals(str(c, "ciphertext_size").toLong(), blob.size.toLong(), str(c, "name"))
            assertEquals(str(c, "ciphertext_sha256"), Vectors.toHex(Codes.sha256(blob)), str(c, "name"))
            c["ciphertext"]?.let { assertEquals(it.jsonPrimitive.content, Vectors.toHex(blob), str(c, "name")) }
        }
    }

    @Test
    fun `decrypts what Python wrote`() {
        for (c in cases) {
            val len = c.getValue("plaintext_length").jsonPrimitive.int
            // Big cases are checked by re-creating the ciphertext, which the hash above ties to Python.
            val blob = encrypt(Vectors.pattern(len), Vectors.hex(str(c, "salt")), Vectors.hex(str(c, "nonce_prefix")))
            assertContentEquals(Vectors.pattern(len), decrypt(blob), str(c, "name"))
            c["ciphertext"]?.let {
                assertContentEquals(Vectors.pattern(len), decrypt(Vectors.hex(it.jsonPrimitive.content)), str(c, "name"))
            }
        }
    }

    @Test
    fun `size formula matches`() {
        for (c in cases) {
            assertEquals(str(c, "ciphertext_size").toLong(), Crypto.ciphertextSize(c.getValue("plaintext_length").jsonPrimitive.int.toLong()))
        }
    }

    @Test
    fun `tampering, truncation and a wrong key are rejected`() {
        val c = cases.first { str(it, "name") == "two_segments" }
        val blob = encrypt(Vectors.pattern(SEG + 1), Vectors.hex(str(c, "salt")), Vectors.hex(str(c, "nonce_prefix")))
        val flipped = blob.copyOf().also { it[100] = (it[100].toInt() xor 1).toByte() }
        assertFailsWith<IntegrityException> { decrypt(flipped) }
        // Dropping the last segment must not look like a complete (shorter) file.
        assertFailsWith<IntegrityException> { decrypt(blob.copyOf(Crypto.HEADER + SEG + Crypto.TAG)) }
        assertFailsWith<IntegrityException> { decrypt(blob.copyOf(Crypto.HEADER + 5)) }
        assertFailsWith<IntegrityException> { decrypt(ByteArray(10)) }
        assertFailsWith<IntegrityException> {
            Crypto.decryptPiece(ByteArray(32) { 9 }, ByteArrayInputStream(blob), ByteArrayOutputStream())
        }
        // Swapping the two segments must fail too.
        val swapped = blob.copyOf()
        System.arraycopy(blob, Crypto.HEADER + SEG + Crypto.TAG, swapped, Crypto.HEADER, Crypto.TAG + 1)
        assertFailsWith<IntegrityException> { decrypt(swapped) }
    }

    private companion object {
        const val SEG = Crypto.SEGMENT
    }
}

class TextTest {
    private val v = Vectors.load("text.json")
    private val master = Vectors.hex(str(v, "master_key"))

    @Test
    fun `matches Python in both directions`() {
        for (c in v.getValue("cases").jsonArray.map { it.jsonObject }) {
            val text = str(c, "plaintext")
            assertEquals(text, Crypto.decryptText(master, str(c, "value")))
            assertEquals(str(c, "value"), Crypto.encryptText(master, text, Vectors.hex(str(c, "nonce"))))
        }
    }

    @Test
    fun `legacy plain text passes through and damage is rejected`() {
        assertEquals("plain", Crypto.decryptText(master, "plain"))
        assertFailsWith<IntegrityException> { Crypto.decryptText(master, "ude1:AAAA") }
        assertFailsWith<IntegrityException> { Crypto.decryptText(master, "ude1:!!!") }
    }
}

class KeySlotTest {
    private val v = Vectors.load("keyslot.json")
    private val keyText = str(v, "key_text")

    @Test
    fun `opens every Python slot with either spelling of the passphrase`() {
        for (c in v.getValue("cases").jsonArray.map { it.jsonObject }) {
            val raw = str(c, "slot").toByteArray()
            assertEquals(keyText, KeySlot.open(raw, str(c, "passphrase")), str(c, "name"))
            assertEquals(keyText, KeySlot.open(raw, str(c, "also_opens_with")), str(c, "name"))
            assertNull(KeySlot.open(raw, "not the right passphrase"))
        }
    }

    @Test
    fun `makes a slot Python layout accepts and we can reopen`() {
        val salt = ByteArray(16) { it.toByte() }
        val nonce = ByteArray(12) { (it + 1).toByte() }
        val raw = KeySlot.make("another long passphrase here", keyText, salt, nonce, n = 1 shl 16)
        assertEquals(keyText, KeySlot.open(raw, "another long passphrase here"))
        assertNull(KeySlot.open(raw, "wrong"))
    }

    @Test
    fun `refuses slots with unsafe or odd settings`() {
        val c = v.getValue("cases").jsonArray.first().jsonObject
        val good = str(c, "slot")
        assertNull(KeySlot.open(good.replace("\"n\":65536", "\"n\":1073741824").toByteArray(), str(c, "passphrase")))
        assertNull(KeySlot.open(good.replace("\"v\":1", "\"v\":2").toByteArray(), str(c, "passphrase")))
        assertNull(KeySlot.open(ByteArray(5000), str(c, "passphrase")))
        assertNull(KeySlot.open("not json".toByteArray(), "x"))
    }
}

class CodesTest {
    private val v = Vectors.load("codes.json")
    private val keyText = str(v, "key_text")

    @Test
    fun `generates the same codes as Python`() {
        val master = Codes.masterOf(keyText)
        assertEquals(str(v, "ud1"), Codes.pairingCode(master))
        assertEquals(str(v, "ud2"), Codes.pairingCode(master, str(v, "client_id") to str(v, "client_secret")))
        assertEquals(str(v, "key_fingerprint"), Codes.fingerprint(master))
    }

    @Test
    fun `parses both kinds, ignoring case and spaces`() {
        val p1 = Codes.parse(str(v, "ud1").lowercase().replace("-", "- "))
        assertEquals(keyText, p1.keyText)
        assertNull(p1.clientId)
        val p2 = Codes.parse(" " + str(v, "ud2") + " ")
        assertEquals(keyText, p2.keyText)
        assertEquals(str(v, "client_id"), p2.clientId)
        assertEquals(str(v, "client_secret"), p2.clientSecret)
        assertEquals(keyText, Codes.parse(keyText).keyText)
    }

    @Test
    fun `rejects typos, truncation and junk`() {
        val ud2 = str(v, "ud2")
        val typo = ud2.substring(0, 20) + (if (ud2[20] == 'A') 'B' else 'A') + ud2.substring(21)
        assertFailsWith<InvalidInputException> { Codes.parse(typo) }
        assertFailsWith<InvalidInputException> { Codes.parse(ud2.dropLast(8)) }
        assertFailsWith<InvalidInputException> { Codes.parse("hello") }
        assertFailsWith<InvalidInputException> { Codes.parse("UD1-ABCD-EFGH") }
        assertFailsWith<InvalidInputException> { Codes.parse("") }
    }
}

class ManifestTest {
    private val v = Vectors.load("manifest.json")
    private val master = Codes.masterOf(str(Vectors.load("codes.json"), "key_text"))

    @Test
    fun `reads the manifest Python wrote`() {
        val m = Manifest.open(Vectors.hex(str(v, "ciphertext")), master)
        assertEquals(1, m.v)
        assertEquals(2, m.accounts.size)
        val alice = m.accounts[0]
        assertEquals("alice@example.com", alice.externalId)
        assertEquals("folderAAA", alice.folderId)
        assertNotNull(alice.creds)
        assertTrue(alice.creds!!.contains("\"refresh_token\":\"1//r\""))
        assertTrue(m.accounts[1].removed)
        assertEquals("Work laptop", m.devices.single().name)
        assertEquals(1700000000.5, alice.updated)
    }

    @Test
    fun `refuses a wrong key and a newer version`() {
        val blob = Vectors.hex(str(v, "ciphertext"))
        assertFailsWith<IntegrityException> { Manifest.open(blob, ByteArray(32) { 1 }) }
        // A newer manifest version: re-encrypt the same content with "v":2.
        val plain = str(v, "plaintext_json").replace("\"v\":1", "\"v\":2")
        val out = ByteArrayOutputStream()
        Crypto.encryptPiece(master, ByteArrayInputStream(plain.toByteArray()), plain.toByteArray().size.toLong(), out)
        assertFailsWith<UnsupportedFormatException> { Manifest.open(out.toByteArray(), master) }
    }
}

class DevicePairingTest {
    private val v = Vectors.load("device_pairing.json")
    private val rid = str(v, "request_id")

    @Test
    fun `keys, code and sealed response match Python`() {
        val newPriv = Vectors.hex(str(v, "new_computer_private"))
        val ephPriv = Vectors.hex(str(v, "approver_ephemeral_private"))
        val newPub = DevicePairing.publicKey(newPriv)
        assertEquals(str(v, "new_computer_public"), Vectors.toHex(newPub))
        assertEquals(str(v, "approver_ephemeral_public"), Vectors.toHex(DevicePairing.publicKey(ephPriv)))
        assertEquals(str(v, "verification_code"), DevicePairing.verificationCode(newPub))

        val nonce = Vectors.hex(str(v, "nonce"))
        val sealed = DevicePairing.seal(rid, newPub, ephPriv, nonce, str(v, "plaintext_code"))
        assertEquals(str(v, "ciphertext"), Vectors.toHex(sealed))
        assertEquals(
            str(v, "plaintext_code"),
            DevicePairing.open(rid, newPriv, Vectors.hex(str(v, "approver_ephemeral_public")), nonce, Vectors.hex(str(v, "ciphertext"))),
        )
    }

    @Test
    fun `a different request id or tampering fails`() {
        val newPriv = Vectors.hex(str(v, "new_computer_private"))
        val epk = Vectors.hex(str(v, "approver_ephemeral_public"))
        val nonce = Vectors.hex(str(v, "nonce"))
        val ct = Vectors.hex(str(v, "ciphertext"))
        assertFailsWith<IntegrityException> { DevicePairing.open("f".repeat(32), newPriv, epk, nonce, ct) }
        assertFailsWith<InvalidInputException> { DevicePairing.open("nope", newPriv, epk, nonce, ct) }
        assertFailsWith<IntegrityException> {
            DevicePairing.open(rid, newPriv, epk, nonce, ct.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
        }
    }
}

class PieceEncryptorTest {
    @Test
    fun `any byte range equals the streamed ciphertext`() {
        val master = ByteArray(32) { (it * 3).toByte() }
        val salt = ByteArray(16) { it.toByte() }
        val prefix = ByteArray(7) { (it + 9).toByte() }
        for (len in listOf(0, 1, 1000, Crypto.SEGMENT, Crypto.SEGMENT + 1, 2 * Crypto.SEGMENT + 77)) {
            val plain = Vectors.pattern(len)
            val whole = ByteArrayOutputStream().also {
                Crypto.encryptPiece(master, ByteArrayInputStream(plain), len.toLong(), it, salt, prefix)
            }.toByteArray()
            val enc = PieceEncryptor(master, ArraySource(plain), salt, prefix)
            assertEquals(whole.size.toLong(), enc.size)
            assertContentEquals(whole, enc.read(0, whole.size + 10), "all of $len")
            for ((off, n) in listOf(0 to 5, 20 to 30, 26 to 3, 27 to 100, whole.size - 20 to 20, whole.size / 2 to 4096)) {
                if (off < 0 || off >= whole.size) continue
                val want = whole.copyOfRange(off, minOf(whole.size, off + n))
                assertContentEquals(want, enc.read(off.toLong(), n), "range $off+$n of $len")
            }
        }
    }
}
