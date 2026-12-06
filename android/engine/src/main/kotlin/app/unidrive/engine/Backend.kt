package app.unidrive.engine

import java.io.OutputStream

/** Free and used space on one storage account. [total] is null for unlimited. */
data class Quota(val total: Long?, val used: Long) {
    fun free(reserve: Long = 0): Long = if (total == null) Long.MAX_VALUE else maxOf(0L, total - used - reserve)
}

/** One object UniDrive stored on an account. [created] is epoch seconds, 0 if unknown. */
data class RemoteObject(
    val remoteId: String,
    val size: Long,
    val properties: Map<String, String> = emptyMap(),
    val description: String = "",
    val created: Double = 0.0,
)

/** What every physical storage account implements (the Kotlin twin of backends/base.py). */
interface StorageBackend {
    fun quota(): Quota

    /**
     * Store all of [source]. [progress] is called with the bytes stored so far and may throw
     * [CancelledException] to stop. Returns the new object's id.
     */
    fun upload(source: ByteSource, properties: Map<String, String>, description: String, progress: (Long) -> Unit = {}): String

    /** Stream an object's bytes into [out]; [progress] gets the bytes received so far. */
    fun download(remoteId: String, out: OutputStream, progress: (Long) -> Unit = {})

    /** Delete permanently. Must not fail if the object is already gone. */
    fun delete(remoteId: String)

    fun updateDescription(remoteId: String, description: String)

    /** Every object UniDrive stored here, optionally only those whose properties match [only]. */
    fun listObjects(only: Map<String, String> = emptyMap()): Sequence<RemoteObject>
}
