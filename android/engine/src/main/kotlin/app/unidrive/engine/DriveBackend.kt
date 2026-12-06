package app.unidrive.engine

import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Where the Google endpoints are. Tests point these at a fake server. */
data class DriveEndpoints(
    val api: String = "https://www.googleapis.com",
    val token: String = GoogleCredentials.TOKEN_URL,
)

/** Turns the long-lived refresh token into short-lived access tokens. */
class TokenSource(
    private val creds: GoogleCredentials,
    private val http: OkHttpClient,
    private val tokenUrl: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var token: String? = null
    private var expiresAt = 0L

    @Synchronized
    fun get(force: Boolean = false): String {
        val cur = token
        if (!force && cur != null && clock() < expiresAt - 60_000) return cur
        val body = FormBody.Builder()
            .add("client_id", creds.clientId).add("client_secret", creds.clientSecret)
            .add("refresh_token", creds.refreshToken).add("grant_type", "refresh_token").build()
        val resp = try {
            http.newCall(Request.Builder().url(tokenUrl).post(body).build()).execute()
        } catch (e: IOException) {
            throw DriveException(0, "Couldn't reach Google to sign in. Check your connection.", e)
        }
        resp.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) {
                val err = runCatching { Json.parseToJsonElement(text).jsonObject["error"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                if (err == "invalid_grant" || err == "invalid_client" || it.code == 400 || it.code == 401) throw AuthExpiredException()
                throw DriveException(it.code, "Google sign-in failed (${it.code}).")
            }
            val o = Json.parseToJsonElement(text).jsonObject
            token = o["access_token"]!!.jsonPrimitive.content
            expiresAt = clock() + (o["expires_in"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 3600L) * 1000
            return token!!
        }
    }
}

/** Google Drive storage account (drive.file scope). The Kotlin twin of backends/gdrive.py. */
class DriveBackend(
    creds: GoogleCredentials,
    folderId: String,
    private val http: OkHttpClient = OkHttpClient(),
    private val endpoints: DriveEndpoints = DriveEndpoints(),
    private val onFolderChange: ((String) -> Unit)? = null,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val clock: () -> Long = System::currentTimeMillis,
    private val chunkSize: Int = TRANSFER_CHUNK,
) : StorageBackend {
    private val tokens = TokenSource(creds, http, endpoints.token, clock)
    @Volatile var folderId: String = checkId(folderId)
        private set
    private var folderOkUntil = 0L

    // ------------------------------------------------------------------ plumbing

    private fun authed(b: Request.Builder, force: Boolean = false) =
        b.header("Authorization", "Bearer " + tokens.get(force))

    /** Sends a request with a bearer token; retries once with a fresh token on 401. */
    private fun call(build: () -> Request.Builder): Response {
        for (attempt in 0..1) {
            val resp = try {
                http.newCall(authed(build(), force = attempt == 1).build()).execute()
            } catch (e: IOException) {
                throw DriveException(0, "Couldn't reach Google Drive. Check your connection.", e)
            }
            if (resp.code != 401 || attempt == 1) return resp
            resp.close()
        }
        error("unreachable")
    }

    /** Like [call] but retries transient failures (429/5xx/network) with backoff. */
    private fun callRetrying(build: () -> Request.Builder): Response {
        var last: DriveException? = null
        for (attempt in 0 until RETRIES) {
            try {
                val resp = call(build)
                if (resp.code != 429 && resp.code < 500) return resp
                last = DriveException(resp.code, describe(resp))
                resp.close()
            } catch (e: DriveException) {
                if (e.status != 0) throw e
                last = e
            }
            sleep(minOf(30_000L, 500L shl attempt))
        }
        throw last!!
    }

    private fun describe(resp: Response): String {
        val text = runCatching { resp.peekBody(64 * 1024).string() }.getOrDefault("")
        val reason = runCatching {
            Json.parseToJsonElement(text).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
        }.getOrNull() ?: resp.message.ifEmpty { "request failed" }
        val hint = when {
            resp.code == 403 && reason.contains("storage", true) -> "This Google account is out of storage space."
            resp.code == 404 -> "A file or UniDrive's folder was not found. It may have been deleted on the Drive website. Refresh and try again."
            resp.code == 429 -> "Google is limiting requests. Wait a few minutes and try again."
            resp.code >= 500 -> "Google Drive had a temporary problem. Try again in a moment."
            else -> null
        }
        return "Google Drive error (${resp.code}): $reason." + (hint?.let { " $it" } ?: "")
    }

    private fun ok(resp: Response): Response {
        if (resp.isSuccessful) return resp
        val msg = describe(resp)
        val code = resp.code
        resp.close()
        throw DriveException(code, msg)
    }

    private fun json(resp: Response): JsonObject = resp.use { Json.parseToJsonElement(ok(it).body!!.string()).jsonObject }

    private fun url(path: String, vararg query: Pair<String, String>) =
        (endpoints.api + path).toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()

    // ------------------------------------------------------------------ account

    /** Stable account id (permissionId) and email of the signed-in account. */
    fun whoami(): Pair<String, String> {
        val u = json(call { Request.Builder().url(url("/drive/v3/about", "fields" to "user(emailAddress,permissionId)")) })
            .getValue("user").jsonObject
        return u.getValue("permissionId").jsonPrimitive.content to u.getValue("emailAddress").jsonPrimitive.content
    }

    override fun quota(): Quota {
        val q = json(call { Request.Builder().url(url("/drive/v3/about", "fields" to "storageQuota")) })
            .getValue("storageQuota").jsonObject
        return Quota(q["limit"]?.jsonPrimitive?.contentOrNull?.toLong(), q["usage"]?.jsonPrimitive?.contentOrNull?.toLong() ?: 0L)
    }

    // ------------------------------------------------------------------ UniDrive's folder

    /** UniDrive's folder in this account, or null if there is none. */
    fun findAppFolder(): String? {
        val q = "mimeType = 'application/vnd.google-apps.folder' and trashed = false and " +
            "appProperties has { key='unidrive' and value='root' }"
        val found = json(call {
            Request.Builder().url(url("/drive/v3/files", "q" to q, "spaces" to "drive", "fields" to "files(id)",
                "pageSize" to "10", "orderBy" to "createdTime"))
        }).getValue("files").jsonArray
        return found.firstOrNull()?.let { checkId(it.jsonObject.getValue("id").jsonPrimitive.content) }
    }

    /** Reuse UniDrive's folder if this account was connected before, otherwise create it. */
    fun findOrCreateAppFolder(): String {
        val q = "mimeType = 'application/vnd.google-apps.folder' and trashed = false and " +
            "appProperties has { key='unidrive' and value='root' }"
        val found = json(call {
            Request.Builder().url(url("/drive/v3/files", "q" to q, "spaces" to "drive", "fields" to "files(id)",
                "pageSize" to "10", "orderBy" to "createdTime"))
        }).getValue("files").jsonArray
        if (found.isNotEmpty()) return checkId(found[0].jsonObject.getValue("id").jsonPrimitive.content)
        val body = buildJsonObject {
            put("name", APP_FOLDER_NAME)
            put("mimeType", "application/vnd.google-apps.folder")
            put("appProperties", buildJsonObject { put("unidrive", "root") })
        }.toString().toRequestBody(JSON)
        return checkId(json(call {
            Request.Builder().url(url("/drive/v3/files", "fields" to "id")).post(body)
        }).getValue("id").jsonPrimitive.content)
    }

    /** If the folder was deleted or trashed on the Drive website, make a fresh one. Once a minute. */
    @Synchronized
    private fun ensureFolder(force: Boolean = false) {
        val now = clock()
        if (!force && now < folderOkUntil) return
        var gone = force
        if (!gone) {
            val resp = callRetrying { Request.Builder().url(url("/drive/v3/files/$folderId", "fields" to "id,trashed")) }
            gone = resp.use {
                if (it.code == 404) true
                else Json.parseToJsonElement(ok(it).body!!.string()).jsonObject["trashed"]?.jsonPrimitive?.contentOrNull == "true"
            }
        }
        if (gone) {
            folderId = findOrCreateAppFolder()
            onFolderChange?.invoke(folderId)
        }
        folderOkUntil = now + 60_000
    }

    // ------------------------------------------------------------------ objects

    override fun listObjects(only: Map<String, String>): Sequence<RemoteObject> = sequence {
        var q = "'$folderId' in parents and trashed = false"
        for ((k, v) in only) {
            require(PROP_RE.matches(k) && PROP_RE.matches(v)) { "unexpected property filter" }
            q += " and appProperties has { key='$k' and value='$v' }"
        }
        var token: String? = null
        while (true) {
            val page = json(callRetrying {
                val args = mutableListOf("q" to q, "pageSize" to "1000", "spaces" to "drive",
                    "fields" to "nextPageToken, files(id, size, appProperties, description, createdTime)")
                token?.let { args += "pageToken" to it }
                Request.Builder().url(url("/drive/v3/files", *args.toTypedArray()))
            })
            for (f in page["files"]?.jsonArray ?: JsonArray(emptyList())) {
                val o = f.jsonObject
                yield(RemoteObject(
                    checkId(o.getValue("id").jsonPrimitive.content),
                    o["size"]?.jsonPrimitive?.contentOrNull?.toLong() ?: 0L,
                    o["appProperties"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap(),
                    o["description"]?.jsonPrimitive?.contentOrNull ?: "",
                    parseTime(o["createdTime"]?.jsonPrimitive?.contentOrNull),
                ))
            }
            token = page["nextPageToken"]?.jsonPrimitive?.contentOrNull ?: return@sequence
        }
    }

    override fun delete(remoteId: String) {
        callRetrying { Request.Builder().url(url("/drive/v3/files/${checkId(remoteId)}")).delete() }.use {
            if (it.code != 404) ok(it)
        }
    }

    override fun updateDescription(remoteId: String, description: String) {
        val body = buildJsonObject { put("description", description) }.toString().toRequestBody(JSON)
        callRetrying { Request.Builder().url(url("/drive/v3/files/${checkId(remoteId)}", "fields" to "id")).patch(body) }
            .use { ok(it) }
    }

    override fun download(remoteId: String, out: OutputStream, progress: (Long) -> Unit) {
        val id = checkId(remoteId)
        var written = 0L
        var failures = 0
        while (true) {
            try {
                // Resume from where the last attempt stopped, so a dropped connection costs little.
                val resp = call {
                    Request.Builder().url(url("/drive/v3/files/$id", "alt" to "media")).apply {
                        if (written > 0) header("Range", "bytes=$written-")
                    }
                }
                resp.use {
                    ok(it)
                    if (written > 0 && it.code != 206) throw DriveException(it.code, "Google Drive could not resume the download.")
                    val src = it.body!!.byteStream()
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        progress(written)
                    }
                }
                return
            } catch (e: IOException) {
                if (++failures >= RETRIES) throw DriveException(0, "The download was interrupted. Check your connection.", e)
                sleep(minOf(30_000L, 500L shl failures))
            } catch (e: DriveException) {
                if (e.status == 0 && ++failures < RETRIES) { sleep(minOf(30_000L, 500L shl failures)); continue }
                throw e
            }
        }
    }

    // ------------------------------------------------------------------ resumable upload

    override fun upload(source: ByteSource, properties: Map<String, String>, description: String, progress: (Long) -> Unit): String {
        require(source.size > 0) { "pieces are never empty" }
        ensureFolder()
        for (attempt in 0..1) {
            try {
                return uploadOnce(source, properties, description, progress)
            } catch (e: DriveException) {
                // The folder vanished after our check: recreate it and try once more.
                if (e.status != 404 || attempt == 1) throw e
                ensureFolder(force = true)
            }
        }
        throw DriveException(0, "Could not upload to Google Drive.")
    }

    private fun uploadOnce(source: ByteSource, properties: Map<String, String>, description: String, progress: (Long) -> Unit): String {
        val meta = buildJsonObject {
            put("name", UUID.randomUUID().toString().replace("-", ""))
            put("parents", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(folderId)) })
            put("appProperties", buildJsonObject { properties.forEach { (k, v) -> put(k, v) } })
            put("description", description)
        }.toString().toRequestBody(JSON)
        val start = callRetrying {
            Request.Builder().url(url("/upload/drive/v3/files", "uploadType" to "resumable", "fields" to "id"))
                .header("X-Upload-Content-Type", "application/octet-stream")
                .header("X-Upload-Content-Length", source.size.toString())
                .post(meta)
        }
        val session = start.use { ok(it).header("Location") ?: throw DriveException(0, "Google Drive did not start the upload.") }
        val total = source.size
        var offset = 0L
        var failures = 0
        progress(0)
        while (true) {
            val len = minOf(chunkSize.toLong(), total - offset).toInt()
            val data = source.read(offset, len)
            if (data.size != len) throw IntegrityException("The file changed while it was being uploaded.")
            val resp = try {
                call {
                    Request.Builder().url(session)
                        .header("Content-Range", "bytes $offset-${offset + len - 1}/$total")
                        .put(data.toRequestBody("application/octet-stream".toMediaType()))
                }
            } catch (e: DriveException) {
                if (e.status != 0) throw e
                null
            }
            if (resp != null) {
                val code = resp.code
                if (code == 200 || code == 201) {
                    return resp.use { checkId(Json.parseToJsonElement(it.body!!.string()).jsonObject.getValue("id").jsonPrimitive.content).also { progress(total) } }
                }
                if (code == 308) {
                    offset = resp.use { committed(it, offset + len) }
                    failures = 0
                    progress(offset)
                    continue
                }
                if (code != 429 && code < 500) { // a real error (e.g. 404 expired session or folder)
                    val msg = describe(resp); resp.close(); throw DriveException(code, msg)
                }
                resp.close()
            }
            // A network error or a 5xx: ask Google how much it kept, then carry on from there.
            if (++failures >= RETRIES) throw DriveException(0, "The upload to Google Drive kept failing. Check your connection and try again.")
            sleep(minOf(30_000L, 500L shl failures))
            offset = try {
                askProgress(session, total, offset)
            } catch (e: AlreadyStored) {
                progress(total)
                return e.id
            }
            progress(offset)
        }
    }

    /** Bytes Google has stored, from a 308 reply's Range header ("bytes=0-N"). */
    private fun committed(resp: Response, fallback: Long): Long {
        val range = resp.header("Range") ?: return 0L
        return (range.substringAfter('-', "").toLongOrNull()?.plus(1)) ?: fallback
    }

    private fun askProgress(session: String, total: Long, current: Long): Long {
        val resp = try {
            call { Request.Builder().url(session).header("Content-Range", "bytes */$total").put(ByteArray(0).toRequestBody(null)) }
        } catch (e: DriveException) {
            return current
        }
        resp.use {
            return when (it.code) {
                308 -> committed(it, current)
                200, 201 -> throw AlreadyStored(checkId(Json.parseToJsonElement(it.body!!.string()).jsonObject.getValue("id").jsonPrimitive.content))
                else -> current
            }
        }
    }

    /** The upload had in fact finished when we asked; carries the new object's id. */
    private class AlreadyStored(val id: String) : RuntimeException()

    companion object {
        /**
         * A backend for an account's UniDrive folder: [folderId] if known, else the folder found
         * (or created, when [create] is set) in the account. Null if there is none and not creating.
         */
        fun connect(
            creds: GoogleCredentials, folderId: String?, http: OkHttpClient = OkHttpClient(),
            endpoints: DriveEndpoints = DriveEndpoints(), create: Boolean = true,
            onFolderChange: ((String) -> Unit)? = null,
        ): DriveBackend {
            if (folderId != null) return DriveBackend(creds, folderId, http, endpoints, onFolderChange)
            val probe = DriveBackend(creds, "bootstrap-probe-id", http, endpoints)
            val found = if (create) probe.findOrCreateAppFolder() else probe.findAppFolder()
                ?: throw NotFoundException("UniDrive's folder was not found in this Google account.")
            return DriveBackend(creds, found, http, endpoints, onFolderChange)
        }

        const val APP_FOLDER_NAME = "UniDrive storage (managed - do not edit)"
        const val TRANSFER_CHUNK = 8 * 1024 * 1024   // a multiple of 256 KiB, as Drive requires
        private const val RETRIES = 5
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val PROP_RE = Regex("^[A-Za-z0-9_]{1,64}$")
        private val DRIVE_ID_RE = Regex("^[A-Za-z0-9_-]{10,200}$")

        fun checkId(value: String): String {
            if (!DRIVE_ID_RE.matches(value)) throw DriveException(0, "Google Drive sent an unexpected id.")
            return value
        }

        fun parseTime(text: String?): Double =
            if (text == null) 0.0 else runCatching { java.time.Instant.parse(text).toEpochMilli() / 1000.0 }.getOrDefault(0.0)
    }
}
