package app.unidrive.engine

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Loads the golden vectors in spec/vectors, generated from the Python engine. */
object Vectors {
    fun load(name: String): JsonObject {
        val dir = System.getProperty("unidrive.spec") ?: error("unidrive.spec is not set")
        return Json.parseToJsonElement(File(dir, "vectors/$name").readText()).jsonObject
    }

    fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    fun toHex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    /** Plaintext byte i is (i mod 251). */
    fun pattern(n: Int): ByteArray = ByteArray(n) { (it % 251).toByte() }
}
