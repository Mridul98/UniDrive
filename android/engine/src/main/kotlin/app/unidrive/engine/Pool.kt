package app.unidrive.engine

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** One storage account of the pool. [id] is stable (the account's external id). */
data class PoolAccount(val id: String, val label: String, val backend: StorageBackend)

/** One stored piece of a file: bytes [offset, offset+length) of the plaintext. */
data class Piece(
    val accountId: String,
    val remoteId: String,
    val offset: Long,
    val length: Long,
    val sha256: String,
    val encrypted: Boolean,
    /** The copy number written on the drive (copies of one file have distinct numbers). */
    val copy: Int = 0,
)

/** A file as found on the drives. [copies] each cover the whole file, pieces ordered by offset. */
data class RemoteFile(
    val nodeId: String,
    val path: List<String>,
    val size: Long,
    val pathTime: Double,
    val modified: Double,
    val copies: List<List<Piece>>,
)

data class ManifestRef(val accountId: String, val remoteId: String, val size: Long, val keyFingerprint: String, val created: Double)

data class ScanResult(
    val files: List<RemoteFile>,
    /** Labels of accounts that could not be read right now. Their files are left out. */
    val unreachable: List<String>,
    /** Pieces that could not be decrypted (written with another key, or damaged). */
    val unreadable: Int,
    /** Files whose pieces do not cover the whole file on any copy. */
    val incomplete: Int,
    val manifests: List<ManifestRef>,
)

/** Reads what UniDrive stored on the drives and groups it into files. */
object PoolScanner {
    private val NODE_ID = Regex("^[0-9a-f]{32}$")
    private val json = Json { ignoreUnknownKeys = true }

    private class Meta(
        val path: String, val size: Long, val pts: Double, val copy: String,
        val off: Long, val len: Long, val sha: String, val enc: Boolean,
        val aid: String, val rid: String, val created: Double,
    )

    private fun decode(master: ByteArray, aid: String, obj: RemoteObject): Meta? = try {
        val d = json.parseToJsonElement(Crypto.decryptText(master, obj.description)).jsonObject
        val p = obj.properties
        Meta(
            path = d.getValue("path").jsonPrimitive.content,
            size = d.getValue("size").jsonPrimitive.longOrNull ?: return null,
            pts = d["pts"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            copy = p["ud_copy"] ?: "0",
            off = p.getValue("ud_off").toLong(),
            len = p.getValue("ud_len").toLong(),
            sha = d["sha"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() } ?: p.getValue("ud_sha"),
            enc = p["ud_enc"] == "1",
            aid = aid, rid = obj.remoteId, created = obj.created,
        )
    } catch (e: Exception) {
        null   // not ours, damaged, or written with another key
    }

    /** The copies whose pieces exactly cover bytes 0..size, each ordered by offset. */
    private fun completeCopies(items: List<Meta>, size: Long): List<List<Piece>> {
        if (size <= 0) return emptyList()
        return items.groupBy { it.copy }.values.mapNotNull { group ->
            val sorted = group.sortedBy { it.off }
            var expected = 0L
            for (m in sorted) {
                if (m.off != expected) return@mapNotNull null
                expected += m.len
            }
            if (expected != size) null
            else sorted.map { Piece(it.aid, it.rid, it.off, it.len, it.sha, it.enc, it.copy.toIntOrNull() ?: 0) }
        }
    }

    fun scan(accounts: List<PoolAccount>, master: ByteArray, progress: (String) -> Unit = {}): ScanResult {
        val groups = LinkedHashMap<String, MutableList<Meta>>()
        val unreachable = mutableListOf<String>()
        val manifests = mutableListOf<ManifestRef>()
        var unreadable = 0
        for (a in accounts) {
            progress("Reading ${a.label}…")
            try {
                for (obj in a.backend.listObjects()) {
                    if (obj.properties["ud_kind"] == "manifest") {
                        manifests += ManifestRef(a.id, obj.remoteId, obj.size, obj.properties["ud_kfp"] ?: "", obj.created)
                        continue
                    }
                    val nid = obj.properties["ud_node"] ?: continue
                    if (!NODE_ID.matches(nid)) continue
                    val m = decode(master, a.id, obj)
                    if (m == null) unreadable++ else groups.getOrPut(nid) { mutableListOf() }.add(m)
                }
            } catch (e: CancelledException) {
                throw e
            } catch (e: UniDriveException) {
                unreachable += a.label
            }
        }
        val files = mutableListOf<RemoteFile>()
        var incomplete = 0
        for ((nid, items) in groups) {
            val newest = items.maxByOrNull { it.pts }!!   // a rename rewrites every piece's description
            val copies = completeCopies(items.filter { it.size == newest.size }, newest.size)
            val parts = try { Paths.split(newest.path) } catch (e: InvalidPathException) { null }
            if (parts.isNullOrEmpty() || copies.isEmpty()) { incomplete++; continue }
            files += RemoteFile(nid, parts, newest.size, newest.pts, items.maxOf { it.created }, copies)
        }
        return ScanResult(files, unreachable, unreadable, incomplete, manifests)
    }
}

/** An entry in a listing. Folder sizes are the sum of everything inside. */
data class Entry(
    val path: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Double,
    val category: String?,
    /** Labels of every account holding any part of the file. */
    val locations: List<String>,
    /** One list of account labels per copy of the file. */
    val copies: List<List<String>>,
    val nodeId: String? = null,
)

/**
 * The folder tree built from the files on the drives. Folders exist only through the paths of
 * the files in them, as on the desktop. Two files claiming the same path both stay: the later
 * one is shown as "name (conflict)".
 */
class FileTree private constructor(private val root: Node, private val labels: Map<String, String>) {
    private class Node(val name: String, val file: RemoteFile?) {
        val children = LinkedHashMap<String, Node>()
        val isDir get() = file == null
    }

    val skipped: Int get() = skippedCount
    private var skippedCount = 0

    companion object {
        /**
         * [emptyFolders] are folders someone made that hold no file yet. Folders are not stored on
         * the drives, so the app remembers these itself (as the desktop does in its catalog).
         */
        fun build(files: List<RemoteFile>, accountLabels: Map<String, String>, emptyFolders: Collection<List<String>> = emptyList()): FileTree {
            val root = Node("", null)
            val tree = FileTree(root, accountLabels)
            // A fixed order, so every device lays out clashes the same way.
            for (f in files.sortedWith(compareBy({ it.pathTime }, { it.nodeId }))) {
                var dir = root
                var ok = true
                for (name in f.path.dropLast(1)) {
                    val next = dir.children.getOrPut(name) { Node(name, null) }
                    if (!next.isDir) { ok = false; break }   // a file is in the way
                    dir = next
                }
                if (!ok) { tree.skippedCount++; continue }
                var name = f.path.last()
                try {
                    while (dir.children.containsKey(name)) name = Paths.validateName("$name (conflict)")
                } catch (e: InvalidPathException) { tree.skippedCount++; continue }
                dir.children[name] = Node(name, f)
            }
            for (parts in emptyFolders) {
                var dir = root
                for (name in parts) {
                    val next = dir.children.getOrPut(name) { Node(name, null) }
                    if (!next.isDir) break
                    dir = next
                }
            }
            return tree
        }
    }

    private fun find(parts: List<String>): Pair<Node, List<String>> {
        var n = root
        for (p in parts) n = n.children[p] ?: throw NotFoundException("'${Paths.join(parts)}' does not exist.")
        return n to parts
    }

    private fun subtreeSize(n: Node): Long = n.file?.size ?: n.children.values.sumOf(::subtreeSize)
    private fun newest(n: Node): Double = n.file?.modified ?: (n.children.values.maxOfOrNull(::newest) ?: 0.0)

    private fun entry(n: Node, parts: List<String>): Entry {
        val f = n.file
        if (f == null) return Entry(Paths.join(parts), n.name.ifEmpty { "/" }, true, subtreeSize(n), newest(n), null, emptyList(), emptyList())
        val copies = f.copies.map { c -> c.map { labels[it.accountId] ?: it.accountId }.distinct() }
        return Entry(Paths.join(parts), n.name, false, f.size, f.modified, Categories.forName(n.name),
            copies.flatten().distinct().sorted(), copies, f.nodeId)
    }

    fun stat(path: String): Entry { val (n, p) = find(Paths.split(path)); return entry(n, p) }

    /** Contents of a folder (a file lists as itself). Folders first, then by name. */
    fun ls(path: String = "/"): List<Entry> {
        val (n, parts) = find(Paths.split(path))
        if (!n.isDir) return listOf(entry(n, parts))
        return n.children.values
            .sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
            .map { entry(it, parts + it.name) }
    }

    /** Files and folders anywhere whose name contains [query], any case. */
    fun search(query: String, limit: Int = 200): List<Entry> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return emptyList()
        val out = mutableListOf<Entry>()
        fun walk(n: Node, parts: List<String>) {
            for (c in n.children.values) {
                val p = parts + c.name
                if (needle in c.name.lowercase()) out += entry(c, p)
                if (c.isDir) walk(c, p)
            }
        }
        walk(root, emptyList())
        return out.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() })).take(limit)
    }

    /** Every folder in the tree, as paths, starting with "/". For choosing where to put something. */
    fun folders(): List<String> {
        val out = mutableListOf("/")
        fun walk(n: Node, parts: List<String>) {
            for (c in n.children.values.sortedBy { it.name.lowercase() }) if (c.isDir) { val p = parts + c.name; out += Paths.join(p); walk(c, p) }
        }
        walk(root, emptyList())
        return out
    }

    fun exists(path: String): Boolean = runCatching { find(Paths.split(path)) }.isSuccess

    fun isDir(path: String): Boolean = runCatching { find(Paths.split(path)).first.isDir }.getOrDefault(false)

    /**
     * Every file at or below [path], each with its path relative to [path] (empty for a file
     * itself), as shown in the tree.
     */
    fun filesUnder(path: String): List<Pair<List<String>, RemoteFile>> {
        val (n, _) = find(Paths.split(path))
        val out = mutableListOf<Pair<List<String>, RemoteFile>>()
        fun walk(x: Node, rel: List<String>) {
            x.file?.let { out += rel to it }
            x.children.values.forEach { walk(it, rel + it.name) }
        }
        walk(n, emptyList())
        return out
    }

    /** The file behind a path, for downloading. */
    fun file(path: String): RemoteFile {
        val (n, parts) = find(Paths.split(path))
        return n.file ?: throw InvalidPathException("'${Paths.join(parts)}' is a folder.")
    }

    val fileCount: Int get() { var c = 0; fun w(n: Node) { if (n.file != null) c++ else n.children.values.forEach(::w) }; w(root); return c }
}

/** Streams a file's pieces from the drives, checking every piece. */
class PoolReader(private val master: ByteArray, private val accounts: Map<String, PoolAccount>) {
    /**
     * Writes the file to the stream [open] returns. If a copy fails (account unreachable, damaged
     * piece) the next copy is tried and [open] is called again for a fresh, empty stream. Callers
     * write to a temporary file and only keep it when this returns. [progress] gets (done, total)
     * and may throw [CancelledException].
     */
    fun get(file: RemoteFile, open: () -> OutputStream, progress: (Long, Long) -> Unit = { _, _ -> }) {
        if (file.copies.isEmpty()) throw IncompleteException("'${Paths.join(file.path)}' is incomplete.")
        var last: Exception? = null
        for (copy in file.copies) {
            val out = open()
            try {
                downloadCopy(copy, out, file, progress)
                out.flush()
                return
            } catch (e: CancelledException) {
                throw e
            } catch (e: UniDriveException) {
                last = e
            } finally {
                runCatching { out.close() }
            }
        }
        throw last!!
    }

    private fun downloadCopy(copy: List<Piece>, out: OutputStream, file: RemoteFile, progress: (Long, Long) -> Unit) {
        var total = 0L
        for (piece in copy) {
            val base = total
            val acct = accounts[piece.accountId] ?: throw DriveException(0, "An account holding part of this file is not connected.")
            val sink = HashingOutputStream(out)
            val target: OutputStream = if (piece.encrypted) DecryptingOutputStream(master, sink) else sink
            acct.backend.download(piece.remoteId, target) { got -> progress(minOf(base + got, file.size), file.size) }
            (target as? DecryptingOutputStream)?.finish()
            if (sink.count != piece.length || sink.hex() != piece.sha256) {
                throw IntegrityException("A piece of '${Paths.join(file.path)}' is corrupted on one drive.")
            }
            total += sink.count
        }
        if (total != file.size) throw IntegrityException("'${Paths.join(file.path)}' is incomplete.")
    }
}

/** Passes bytes through while counting them and computing their SHA-256. */
class HashingOutputStream(private val out: OutputStream) : OutputStream() {
    private val md = MessageDigest.getInstance("SHA-256")
    var count = 0L
        private set

    override fun write(b: Int) { write(byteArrayOf(b.toByte()), 0, 1) }
    override fun write(b: ByteArray, off: Int, len: Int) {
        md.update(b, off, len); count += len; out.write(b, off, len)
    }
    override fun flush() = out.flush()
    fun hex(): String = md.clone().let { (it as MessageDigest).digest() }.joinToString("") { "%02x".format(it) }
}
