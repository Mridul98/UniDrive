package app.unidrive.engine

/** One drive's numbers. [status] is "ok", "auth_expired" or "unreachable". */
data class DriveUsage(
    val id: String,
    val label: String,
    val status: String,
    val message: String,
    /** Null = unlimited, or not known when the drive can't be reached. */
    val total: Long?,
    val used: Long?,
    val free: Long?,
    /** Bytes of UniDrive's own pieces on this drive, by file type. */
    val byType: Map<String, Long>,
    val files: Int,
    /** Files with no complete copy anywhere else. */
    val onlyHere: Int,
) { val unidriveBytes: Long get() = byType.values.sum() }

data class TypeUse(val category: String, val files: Int, val bytes: Long)

data class PoolUsage(
    val files: Int,
    val storedBytes: Long,
    val drives: List<DriveUsage>,
    val byType: List<TypeUse>,
    val largest: List<Pair<String, Long>>,
    val poolTotal: Long?,
    val poolUsed: Long,
    val poolFree: Long?,
)

/** The numbers on the Storage and Accounts screens (the Kotlin twin of the engine's usage()). */
object Usage {
    fun compute(accounts: List<PoolAccount>, scan: ScanResult, reserveBytes: Long = 200L * 1024 * 1024): PoolUsage {
        val files = scan.files
        fun cat(f: RemoteFile) = Categories.forName(f.path.last())
        val drives = accounts.map { a ->
            var status = "ok"; var message = ""
            var total: Long? = null; var used: Long? = null; var free: Long? = null
            try {
                val q = a.backend.quota()
                total = q.total; used = q.used; free = if (q.total == null) null else q.free(reserveBytes)
            } catch (e: AuthExpiredException) { status = "auth_expired"; message = e.message ?: "" }
            catch (e: UniDriveException) { status = "unreachable"; message = e.message ?: "Could not reach this account right now." }
            val byType = HashMap<String, Long>()
            var held = 0; var onlyHere = 0
            for (f in files) {
                val mine = f.copies.flatten().filter { it.accountId == a.id }
                if (mine.isEmpty()) continue
                held++
                byType.merge(cat(f), mine.sumOf { it.length }, Long::plus)
                if (f.copies.all { c -> c.any { it.accountId == a.id } }) onlyHere++
            }
            DriveUsage(a.id, a.label, status, message, total, used, free, byType, held, onlyHere)
        }
        val ok = drives.filter { it.status == "ok" }
        val unlimited = ok.any { it.total == null }
        val byType = files.groupBy(::cat).map { (c, fs) -> TypeUse(c, fs.size, fs.sumOf { it.size }) }.sortedByDescending { it.bytes }
        return PoolUsage(
            files.size, files.sumOf { it.size }, drives, byType,
            files.sortedByDescending { it.size }.take(10).map { Paths.join(it.path) to it.size },
            if (unlimited) null else ok.sumOf { it.total ?: 0L },
            ok.sumOf { it.used ?: 0L },
            if (unlimited) null else ok.sumOf { it.free ?: 0L },
        )
    }
}
