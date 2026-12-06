package app.unidrive.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A storage account held in memory. [failWith] makes every call fail, like an unreachable drive. */
class MemoryBackend(val name: String = "mem") : StorageBackend {
    class Obj(val id: String, var data: ByteArray, val props: Map<String, String>, var description: String, val created: Double)

    val objects = linkedMapOf<String, Obj>()
    var failWith: UniDriveException? = null
    var downloads = 0
    var clock = 1_700_000_000.0
    var capacity: Long = 1L shl 40

    private fun check() { failWith?.let { throw it } }

    override fun quota() = Quota(capacity, objects.values.sumOf { it.data.size.toLong() })

    override fun upload(source: ByteSource, properties: Map<String, String>, description: String, progress: (Long) -> Unit): String {
        check()
        val id = UUID.randomUUID().toString().replace("-", "")
        val data = source.read(0, source.size.toInt())
        progress(source.size)   // like a real upload, a cancel here means nothing was stored
        objects[id] = Obj(id, data, properties, description, clock++)
        return id
    }

    override fun download(remoteId: String, out: OutputStream, progress: (Long) -> Unit) {
        check()
        downloads++
        val d = (objects[remoteId] ?: throw DriveException(404, "not found")).data
        var done = 0
        while (done < d.size) {
            val n = minOf(70_000, d.size - done)
            out.write(d, done, n); done += n; progress(done.toLong())
        }
    }

    override fun delete(remoteId: String) { check(); objects.remove(remoteId) }
    override fun updateDescription(remoteId: String, description: String) { check(); objects[remoteId]?.description = description }

    override fun listObjects(only: Map<String, String>): Sequence<RemoteObject> {
        check()
        return objects.values.filter { o -> only.all { (k, v) -> o.props[k] == v } }
            .map { RemoteObject(it.id, it.data.size.toLong(), it.props, it.description, it.created) }.asSequence()
    }
}

/** Reads a folder written by the Python engine's simulated drive: <id> plus <id>.meta JSON. */
class LocalDirBackend(private val root: File) : StorageBackend {
    override fun quota() = Quota(null, 0)
    override fun upload(source: ByteSource, properties: Map<String, String>, description: String, progress: (Long) -> Unit): String = error("read-only")
    override fun delete(remoteId: String) = error("read-only")
    override fun updateDescription(remoteId: String, description: String) = error("read-only")

    override fun download(remoteId: String, out: OutputStream, progress: (Long) -> Unit) {
        val f = File(root, remoteId)
        out.write(f.readBytes()); progress(f.length())
    }

    override fun listObjects(only: Map<String, String>): Sequence<RemoteObject> =
        (root.listFiles() ?: emptyArray()).filter { it.isFile && !it.name.endsWith(".meta") }.mapNotNull { f ->
            val meta = Json.parseToJsonElement(File(root, f.name + ".meta").readText()).jsonObject
            val props = meta["properties"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
            if (only.any { (k, v) -> props[k] != v }) null
            else RemoteObject(f.name, f.length(), props, meta["description"]?.jsonPrimitive?.content ?: "", f.lastModified() / 1000.0)
        }.asSequence()
}

/** Writes pieces the way the engine does, so tests can build pools without the Python engine. */
object PoolWriter {
    val master = ByteArray(32) { (it * 5 + 1).toByte() }

    fun node(n: Int) = "%032x".format(n)

    /** Stores [data] as one piece per (account, range). [copy] numbers the copy. */
    fun put(
        accounts: List<MemoryBackend>, nodeId: String, path: String, data: ByteArray, pts: Double = 1.0,
        copy: Int = 0, split: List<Int>? = null, master: ByteArray = this.master,
    ): List<String> {
        val cuts = split ?: listOf(data.size)
        var off = 0
        val ids = mutableListOf<String>()
        for ((i, len) in cuts.withIndex()) {
            val part = data.copyOfRange(off, off + len)
            val sha = Codes.sha256(part).joinToString("") { "%02x".format(it) }
            val desc = Crypto.encryptText(master, buildJsonObject {
                put("path", path); put("size", data.size.toLong()); put("sha", sha); put("pts", pts)
            }.toString())
            val enc = PieceEncryptor(master, ArraySource(part))
            ids += accounts[i % accounts.size].upload(enc, mapOf(
                "ud_node" to nodeId, "ud_copy" to copy.toString(), "ud_off" to off.toString(),
                "ud_len" to len.toString(), "ud_enc" to "1"), desc)
            off += len
        }
        return ids
    }

    /** The description a piece carries: path, whole-file size, sha of this piece, path time. */
    fun describe(path: String, data: ByteArray, pts: Double, master: ByteArray = this.master): String =
        Crypto.encryptText(master, buildJsonObject {
            put("path", path); put("size", data.size.toLong())
            put("sha", Codes.sha256(data).joinToString("") { "%02x".format(it) }); put("pts", pts)
        }.toString())

    fun bytes(n: Int, seed: Int = 1) = ByteArray(n) { ((it * 31 + seed) % 251).toByte() }
}

fun readAll(reader: PoolReader, file: RemoteFile): ByteArray {
    val out = ByteArrayOutputStream()
    reader.get(file, { out.reset(); out })
    return out.toByteArray()
}
