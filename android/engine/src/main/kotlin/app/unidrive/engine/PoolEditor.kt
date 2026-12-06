package app.unidrive.engine

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A view of a byte range [offset, offset+length) of another source. */
class SliceSource(private val inner: ByteSource, private val offset: Long, override val size: Long) : ByteSource {
    override fun read(offset: Long, length: Int): ByteArray {
        val want = minOf(length.toLong(), size - offset).toInt().coerceAtLeast(0)
        if (want == 0) return ByteArray(0)
        return inner.read(this.offset + offset, want)
    }
}

/**
 * Changes to the pool: store a file, delete, move and rename. Nothing is kept locally: the drives
 * are the only record, exactly as [PoolScanner] reads them back, so a change made here shows up
 * on the desktop at its next sync and the other way round.
 */
class PoolEditor(
    private val master: ByteArray,
    private val accounts: List<PoolAccount>,
    /** Space left alone on every drive for the owner's other things (the desktop reserves 200 MiB). */
    private val reserveBytes: Long = 200L * 1024 * 1024,
    private val clock: () -> Double = { System.currentTimeMillis() / 1000.0 },
    /** Accounts new files must not be placed on (paused on this device). Reading and deleting still work. */
    private val paused: () -> Set<String> = { emptySet() },
) {
    private val byId = accounts.associateBy { it.id }
    private val inflight = HashMap<String, Long>()

    // ------------------------------------------------------------ placement
    private fun freeSpace(): Map<String, Long> {
        if (accounts.none { it.id !in paused() }) throw InsufficientSpaceException("No storage accounts are connected yet, or all of them are paused.")
        val out = LinkedHashMap<String, Long>()
        for (a in accounts.filter { it.id !in paused() }) {
            try { out[a.id] = a.backend.quota().free(reserveBytes) }
            catch (e: CancelledException) { throw e }
            catch (e: AuthExpiredException) { throw e }
            catch (e: UniDriveException) { /* unreachable now: skip it for placement */ }
        }
        return out
    }

    /** Automatic placement: [(account, offset, length)]. Reserves the space until [release]. */
    @Synchronized
    private fun plan(size: Long): List<Triple<String, Long, Long>> {
        if (size == 0L) return emptyList()
        val avail = freeSpace().mapValues { it.value - (inflight[it.key] ?: 0L) }
        if (avail.isEmpty()) throw InsufficientSpaceException("No storage account is reachable right now.")
        val best = avail.maxByOrNull { it.value }!!
        val plan = if (best.value >= size) listOf(Triple(best.key, 0L, size)) else {
            val pooled = avail.values.sumOf { maxOf(0L, it) }
            if (pooled < size) throw InsufficientSpaceException(
                "Not enough space: this file needs ${"%,d".format(size)} bytes, all drives together have ${"%,d".format(pooled)} bytes free.")
            var off = 0L
            val parts = mutableListOf<Triple<String, Long, Long>>()
            for ((id, free) in avail.entries.sortedByDescending { it.value }) {
                val take = minOf(free, size - off)
                if (take > 0) { parts += Triple(id, off, take); off += take }
                if (off >= size) break
            }
            parts
        }
        plan.forEach { (id, _, len) -> inflight[id] = (inflight[id] ?: 0L) + len }
        return plan
    }

    /** Manual placement: a whole copy on one chosen account. */
    @Synchronized
    private fun planOn(accountId: String, size: Long): List<Triple<String, Long, Long>> {
        val acct = byId[accountId] ?: throw NotFoundException("That account is not connected.")
        if (accountId in paused()) throw InsufficientSpaceException("'${acct.label}' is paused. Resume it to store files there.")
        if (size == 0L) return emptyList()
        val free = try { acct.backend.quota().free(reserveBytes) }
        catch (e: CancelledException) { throw e }
        catch (e: UniDriveException) { throw InsufficientSpaceException("'${acct.label}' can't be reached right now.") }
        if (free - (inflight[accountId] ?: 0L) < size) throw InsufficientSpaceException("'${acct.label}' doesn't have room for this file.")
        inflight[accountId] = (inflight[accountId] ?: 0L) + size
        return listOf(Triple(accountId, 0L, size))
    }

    @Synchronized
    private fun release(plan: List<Triple<String, Long, Long>>) {
        plan.forEach { (id, _, len) -> inflight[id] = (inflight[id] ?: 0L) - len }
    }

    // --------------------------------------------------------------- pieces
    private fun description(path: List<String>, size: Long, sha: String, pts: Double) =
        Crypto.encryptText(master, buildJsonObject {
            put("path", Paths.join(path)); put("size", size); put("sha", sha); put("pts", pts)
        }.toString())

    private fun sha256Of(source: ByteSource): String {
        val md = MessageDigest.getInstance("SHA-256")
        var pos = 0L
        while (pos < source.size) {
            val buf = source.read(pos, 1 shl 20)
            if (buf.isEmpty()) throw IntegrityException("The file changed while it was being read.")
            md.update(buf); pos += buf.size
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun deletePieces(pieces: List<Pair<String, String>>) {
        for ((aid, rid) in pieces) {
            try { byId[aid]?.backend?.delete(rid) } catch (e: UniDriveException) { /* left for the desktop's cleanup of unreferenced pieces */ }
        }
    }

    /**
     * Stores [source] at [dest]. With [targets] (account ids) a whole copy goes on each; otherwise
     * the file is placed automatically (split over drives if no single one has room). An existing
     * file at [dest] is replaced only when [overwrite] is set and only after the new one is safe.
     * [progress] gets (bytes stored, total) and may throw [CancelledException]; whatever was
     * stored is removed again on any failure.
     */
    fun put(
        dest: List<String>, source: ByteSource, existing: RemoteFile? = null, overwrite: Boolean = false,
        targets: List<String>? = null, progress: (Long, Long) -> Unit = { _, _ -> },
    ) {
        if (dest.isEmpty()) throw InvalidPathException("Choose a file name.")
        dest.forEach(Paths::validateName)
        if (existing != null && !overwrite) throw AlreadyExistsException("'${Paths.join(dest)}' already exists.")
        val size = source.size
        // A piece is what proves a file exists, and an empty file has none.
        if (size == 0L) throw InvalidPathException("Empty files can't be stored.")
        val plans = if (!targets.isNullOrEmpty()) {
            val made = mutableListOf<List<Triple<String, Long, Long>>>()
            try { for (t in targets.distinct()) made += planOn(t, size) }
            catch (e: Throwable) { made.forEach(::release); throw e }
            made
        } else listOf(plan(size))

        val nodeId = UUID.randomUUID().toString().replace("-", "")
        val pts = clock()
        val total = size * plans.size
        val stored = mutableListOf<Pair<String, String>>()
        try {
            for ((copy, plan) in plans.withIndex()) storeCopy(nodeId, dest, source, plan, copy, pts, copy * size, total, stored, progress)
        } catch (e: Throwable) {
            deletePieces(stored)
            throw e
        } finally {
            plans.forEach(::release)
        }
        existing?.let { deletePieces(it.copies.flatten().map { p -> p.accountId to p.remoteId }) }
    }

    /** Uploads one whole copy of [source] following [plan]; every stored piece is noted in [stored]. */
    private fun storeCopy(
        nodeId: String, dest: List<String>, source: ByteSource, plan: List<Triple<String, Long, Long>>, copy: Int,
        pts: Double, baseBytes: Long, total: Long, stored: MutableList<Pair<String, String>>, progress: (Long, Long) -> Unit,
    ) {
        val size = source.size
        for ((aid, off, len) in plan) {
            val slice = SliceSource(source, off, len)
            val sha = sha256Of(slice)
            val base = baseBytes + off
            val enc = PieceEncryptor(master, slice)
            val rid = byId.getValue(aid).backend.upload(
                enc,
                mapOf("ud_node" to nodeId, "ud_copy" to copy.toString(), "ud_off" to off.toString(),
                    "ud_len" to len.toString(), "ud_enc" to "1"),
                description(dest, size, sha, pts),
            ) { sent -> progress(minOf(base + sent * len / maxOf(1L, enc.size), total), total) }
            stored += aid to rid
        }
    }

    /**
     * Keeps exactly one whole copy of [file] on each of [targets] (account ids). Copies already
     * on a chosen drive stay, new ones are uploaded, and every other copy (split ones too) is
     * removed once the new ones are safe. The file is read back through [reader] into [temp].
     */
    fun setLocations(
        file: RemoteFile, targets: List<String>, reader: PoolReader, temp: File,
        progress: (String) -> Unit = {}, bytes: (Long, Long) -> Unit = { _, _ -> },
    ) {
        val want = targets.distinct()
        if (want.isEmpty()) throw InvalidPathException("Choose at least one account.")
        want.forEach { if (it !in byId) throw NotFoundException("That account is not connected.") }
        val whole = LinkedHashMap<String, Int>()      // account -> index in file.copies
        file.copies.forEachIndexed { i, c -> c.map { it.accountId }.distinct().singleOrNull()?.let { whole.putIfAbsent(it, i) } }
        val keep = want.mapNotNull { whole[it] }.toSet()
        val add = want.filter { it !in whole }
        val drop = file.copies.indices.filter { it !in keep }
        val fresh = mutableListOf<Pair<String, String>>()
        if (add.isNotEmpty()) {
            progress("Reading the file…")
            try {
                val units = add.size + 1L          // one read, then one upload per new copy
                reader.get(file, { temp.outputStream() }) { d, t -> bytes(d, t * units) }
                FileSource(temp).use { src ->
                    var next = (file.copies.flatten().maxOfOrNull { it.copy } ?: -1) + 1
                    for ((n, t) in add.withIndex()) {
                        progress("Copying to ${byId.getValue(t).label}…")
                        val plan = planOn(t, src.size)
                        try {
                            storeCopy(file.nodeId, file.path, src, plan, next++, file.pathTime, 0L, src.size, fresh) { d, _ -> bytes(src.size * (n + 1) + d, src.size * units) }
                        } finally { release(plan) }
                    }
                }
            } catch (e: Throwable) {
                deletePieces(fresh)
                throw e
            } finally {
                temp.delete()
            }
        }
        deletePieces(drop.flatMap { file.copies[it].map { p -> p.accountId to p.remoteId } })
    }

    /** Deletes every piece of [files] (all copies). Returns how many files went. */
    fun delete(files: List<RemoteFile>): Int {
        deletePieces(files.flatMap { f -> f.copies.flatten().map { it.accountId to it.remoteId } })
        return files.size
    }

    /**
     * Gives each file a new path, by rewriting the recovery note on each of its pieces. Not
     * all-or-nothing: if a drive is unreachable that file keeps its old path and the exception
     * is thrown after the others are done.
     */
    fun rename(moves: List<Pair<RemoteFile, List<String>>>) {
        val pts = clock()
        var failure: UniDriveException? = null
        for ((file, newPath) in moves) {
            newPath.forEach(Paths::validateName)
            try {
                val desc = { p: Piece -> description(newPath, file.size, p.sha256, pts) }
                for (copy in file.copies) for (p in copy) {
                    byId[p.accountId]?.backend?.updateDescription(p.remoteId, desc(p))
                        ?: throw DriveException(0, "An account holding part of this file is not connected.")
                }
            } catch (e: CancelledException) {
                throw e
            } catch (e: UniDriveException) {
                failure = failure ?: e
            }
        }
        failure?.let { throw it }
    }

    // ------------------------------------------------------- tree-level ops
    /** Deletes a file, or a folder with everything in it. */
    fun remove(tree: FileTree, path: String): Int {
        if (Paths.split(path).isEmpty()) throw InvalidPathException("The root folder cannot be deleted.")
        return delete(tree.filesUnder(path).map { it.second })
    }

    /**
     * Moves or renames. If [dst] is an existing folder the item goes inside it; otherwise [dst] is
     * its new path. Returns the final path.
     */
    fun move(tree: FileTree, src: String, dst: String): String {
        val s = Paths.split(src)
        if (s.isEmpty()) throw InvalidPathException("The root folder cannot be moved.")
        var d = Paths.split(dst)
        if (tree.isDir(dst)) d = d + s.last()
        if (d.isEmpty()) throw InvalidPathException("Invalid destination.")
        if (d == s) return Paths.join(d)
        if (d.size > s.size && d.subList(0, s.size) == s && tree.isDir(src)) throw InvalidPathException("A folder cannot be moved inside itself.")
        val target = Paths.join(d)
        if (tree.exists(target)) throw AlreadyExistsException("'$target' already exists.")
        if (d.size > 1 && tree.exists(Paths.join(d.dropLast(1))) && !tree.isDir(Paths.join(d.dropLast(1)))) {
            throw InvalidPathException("'${Paths.join(d.dropLast(1))}' is a file.")
        }
        rename(tree.filesUnder(src).map { (rel, f) -> f to d + rel })
        return target
    }
}
