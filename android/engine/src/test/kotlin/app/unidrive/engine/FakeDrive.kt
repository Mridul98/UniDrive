package app.unidrive.engine

import java.net.URLDecoder
import java.util.UUID
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A small in-memory Google Drive + token endpoint, enough to test [DriveBackend] offline. */
class FakeDrive : AutoCloseable {
    class Item(
        val id: String, var name: String, val isFolder: Boolean, val parent: String?,
        val props: MutableMap<String, String>, var description: String, var data: ByteArray = ByteArray(0),
        var trashed: Boolean = false,
    ) {
        /** Creation order, so listings can tell which object is newer. */
        val seq: Long = next++
        companion object { private var next = 0L }
    }

    val files = linkedMapOf<String, Item>()
    private class Session(val meta: JsonObject, val buf: java.io.ByteArrayOutputStream = java.io.ByteArrayOutputStream())
    private val sessions = mutableMapOf<String, Session>()
    val server = MockWebServer()

    var refreshToken = "good-refresh"
    var tokenRequests = 0
    var failChunks = 0                 // answer this many chunk PUTs with 503 (after storing nothing)
    var dropAckOnce = false            // store a chunk but answer 503, so the client must ask progress
    var rejectFirstApiCall401 = false
    var pageSize = 2
    var quotaLimit: Long? = 15L * 1024 * 1024 * 1024
    var quotaUsage = 1234L
    val requests = mutableListOf<String>()

    private fun idOf() = UUID.randomUUID().toString().replace("-", "").take(28)

    fun addFolder(): Item = Item(idOf(), "UniDrive storage (managed - do not edit)", true, null,
        mutableMapOf("unidrive" to "root"), "").also { files[it.id] = it }

    fun addPiece(folder: String, props: Map<String, String>, data: ByteArray, description: String = ""): Item =
        Item(idOf(), idOf(), false, folder, props.toMutableMap(), description, data).also { files[it.id] = it }

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code)
        .setHeader("Content-Type", "application/json").setBody(body)

    private fun q(req: RecordedRequest, name: String) = req.requestUrl?.queryParameter(name)

    private val dispatcher = object : Dispatcher() {
        @Synchronized
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl!!.encodedPath
            requests += "${request.method} $path"
            if (path == "/token") {
                tokenRequests++
                val form = request.body.readUtf8()
                return if (form.contains("refresh_token=$refreshToken")) json(200, """{"access_token":"tok$tokenRequests","expires_in":3600}""")
                else json(400, """{"error":"invalid_grant"}""")
            }
            if (request.getHeader("Authorization") != "Bearer tok$tokenRequests" || rejectFirstApiCall401) {
                rejectFirstApiCall401 = false
                return json(401, """{"error":{"message":"expired"}}""")
            }
            return when {
                path == "/drive/v3/about" && q(request, "fields")!!.startsWith("user") ->
                    json(200, """{"user":{"emailAddress":"a@example.com","permissionId":"perm1"}}""")
                path == "/drive/v3/about" ->
                    json(200, """{"storageQuota":{${quotaLimit?.let { "\"limit\":\"$it\"," } ?: ""}"usage":"$quotaUsage"}}""")
                path == "/drive/v3/files" && request.method == "GET" -> list(request)
                path == "/drive/v3/files" && request.method == "POST" -> createFolder(request)
                path == "/upload/drive/v3/files" -> startUpload(request)
                path.startsWith("/session/") -> chunk(request, path.removePrefix("/session/"))
                path.startsWith("/drive/v3/files/") -> one(request, path.removePrefix("/drive/v3/files/"))
                else -> json(404, """{"error":{"message":"no route $path"}}""")
            }
        }
    }

    init {
        server.dispatcher = dispatcher
        server.start()
    }

    val endpoints get() = DriveEndpoints(server.url("").toString().trimEnd('/'), server.url("/token").toString())

    private fun list(req: RecordedRequest): MockResponse {
        val query = q(req, "q")!!
        val parent = Regex("'([^']+)' in parents").find(query)?.groupValues?.get(1)
        val wantFolder = query.contains("mimeType = 'application/vnd.google-apps.folder'")
        val needs = Regex("appProperties has \\{ key='(\\w+)' and value='(\\w+)' \\}").findAll(query)
            .map { it.groupValues[1] to it.groupValues[2] }.toList()
        val hits = files.values.filter {
            !it.trashed && (parent == null || it.parent == parent) && it.isFolder == wantFolder &&
                needs.all { (k, v) -> it.props[k] == v }
        }
        val from = q(req, "pageToken")?.toInt() ?: 0
        val limit = minOf(pageSize, q(req, "pageSize")!!.toInt())
        val page = hits.drop(from).take(limit)
        val next = if (from + limit < hits.size) ""","nextPageToken":"${from + limit}"""" else ""
        val items = page.joinToString(",") {
            val props = it.props.entries.joinToString(",") { (k, v) -> "\"$k\":\"$v\"" }
            """{"id":"${it.id}","size":"${it.data.size}","appProperties":{$props},"description":${Json.encodeToString(kotlinx.serialization.serializer<String>(), it.description)},"createdTime":"${java.time.Instant.parse("2026-01-02T03:04:05Z").plusSeconds(it.seq)}"}"""
        }
        return json(200, """{"files":[$items]$next}""")
    }

    private fun createFolder(req: RecordedRequest): MockResponse {
        val o = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        val item = Item(idOf(), o["name"]!!.jsonPrimitive.content, true, null,
            o["appProperties"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }.toMutableMap(), "")
        files[item.id] = item
        return json(200, """{"id":"${item.id}"}""")
    }

    private fun one(req: RecordedRequest, id: String): MockResponse {
        val item = files[id]
        if (item == null || (req.method != "GET" && item.trashed)) return json(404, """{"error":{"message":"File not found: $id."}}""")
        return when (req.method) {
            "GET" -> if (q(req, "alt") == "media") {
                val from = req.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                MockResponse().setResponseCode(if (from > 0) 206 else 200).setBody(Buffer().write(item.data.copyOfRange(from, item.data.size)))
            } else json(200, """{"id":"$id","trashed":${item.trashed}}""")
            "DELETE" -> { files.remove(id); MockResponse().setResponseCode(204) }
            "PATCH" -> {
                item.description = Json.parseToJsonElement(req.body.readUtf8()).jsonObject["description"]!!.jsonPrimitive.content
                json(200, """{"id":"$id"}""")
            }
            else -> json(405, "{}")
        }
    }

    private fun startUpload(req: RecordedRequest): MockResponse {
        val meta = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        val parent = meta["parents"]!!.jsonArray[0].jsonPrimitive.content
        if (files[parent]?.trashed != false) return json(404, """{"error":{"message":"File not found: $parent."}}""")
        val sid = idOf()
        sessions[sid] = Session(meta)
        return MockResponse().setResponseCode(200).setHeader("Location", server.url("/session/$sid").toString())
    }

    private fun chunk(req: RecordedRequest, sid: String): MockResponse {
        val s = sessions[sid] ?: return json(404, """{"error":{"message":"session"}}""")
        val range = req.getHeader("Content-Range")!!
        val body = req.body.readByteArray()
        if (range.startsWith("bytes */")) {
            return if (s.buf.size() == 0) MockResponse().setResponseCode(308) else
                MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-${s.buf.size() - 1}")
        }
        if (failChunks > 0) { failChunks--; return json(503, """{"error":{"message":"backend error"}}""") }
        val (start, end, total) = Regex("bytes (\\d+)-(\\d+)/(\\d+)").find(range)!!.destructured
        check(start.toInt() == s.buf.size()) { "chunk out of order: $start vs ${s.buf.size()}" }
        s.buf.write(body)
        if (dropAckOnce) { dropAckOnce = false; return json(503, "{}") }
        if (end.toInt() + 1 < total.toInt()) {
            return MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-$end")
        }
        val item = Item(idOf(), s.meta["name"]!!.jsonPrimitive.content, false, s.meta["parents"]!!.jsonArray[0].jsonPrimitive.content,
            s.meta["appProperties"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }.toMutableMap(),
            s.meta["description"]!!.jsonPrimitive.content, s.buf.toByteArray())
        files[item.id] = item
        sessions.remove(sid)
        return json(200, """{"id":"${item.id}"}""")
    }

    override fun close() = server.shutdown()
}
