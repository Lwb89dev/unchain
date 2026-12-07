package app.unchain.protocol.blossom

import app.unchain.core.common.sha256
import app.unchain.core.common.toHex
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.nowSeconds
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * An in-memory Blossom server that enforces BUD-11 the way the spec says, so a client that builds
 * a sloppy token fails here.
 */
class FakeBlossomServer(
    /** BUD-13 endpoints; false imitates a server that only speaks BUD-02/04. */
    var pathEndpoints: Boolean = true,
    /** Imitates servers (such as blossom.primal.net) that reject unpadded base64url with HTTP 400. */
    var requireLegacyBase64With400: Boolean = false,
) : AutoCloseable {
    private val server = MockWebServer()
    val blobs = ConcurrentHashMap<String, ByteArray>()
    val requests = CopyOnWriteArrayList<String>()

    /** Force a status on uploads, e.g. 402 or 413. */
    @Volatile
    var rejectUploadWith: Int? = null

    /** Report a wrong hash, as a broken or malicious server would. */
    @Volatile
    var lieAboutHash = false

    /** Silently corrupts nothing but drops the connection midway through an upload. */
    @Volatile
    var lastToken: NostrEvent? = null

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = handle(request)
        }
        server.start()
    }

    val url: String get() = server.url("/").toString().trimEnd('/')

    private fun response(code: Int, body: String = "", vararg headers: Pair<String, String>): MockResponse =
        MockResponse.Builder().code(code).body(body)
            .apply { headers.forEach { addHeader(it.first, it.second) } }.build()

    private fun reason(code: Int, reason: String) = response(code, "", "X-Reason" to reason)

    private fun handle(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath.removePrefix("/")
        requests.add("${request.method} /$path")
        val hash = path.substringBefore('.')
        return when {
            request.method == "OPTIONS" -> options(path)
            request.method == "HEAD" && path == "upload" -> preflight(request)
            request.method == "PUT" && path == "upload" -> upload(request, null)
            request.method == "PUT" && path == "mirror" -> legacyMirror(request)
            request.method == "PUT" && hash.length == 64 && pathEndpoints -> upload(request, hash)
            request.method == "POST" && hash.length == 64 && pathEndpoints -> mirror(request, hash, request.body!!.utf8().lines())
            request.method == "GET" && path.startsWith("list/") -> list(request, path.removePrefix("list/"))
            request.method == "DELETE" && hash.length == 64 -> delete(request, hash)
            (request.method == "GET" || request.method == "HEAD") && hash.length == 64 -> get(request, hash)
            else -> response(404)
        }
    }

    private fun options(path: String): MockResponse {
        if (!pathEndpoints) return response(404)
        val methods = when {
            path == "upload" -> "HEAD, PUT, OPTIONS"
            path == "mirror" -> "PUT, OPTIONS"
            path.startsWith("list/") -> "GET, OPTIONS"
            path == "media" -> "OPTIONS"
            else -> "GET, HEAD, PUT, POST, DELETE, OPTIONS"
        }
        return response(204, "", "Allow" to methods, "Access-Control-Allow-Methods" to methods)
    }

    /** BUD-11 (or strict legacy standard Base64 when [requireLegacyBase64With400] is set) validation. */
    private fun token(request: RecordedRequest, verb: String, hash: String?): NostrEvent? {
        val header = request.headers["Authorization"] ?: return null
        if (!header.startsWith("Nostr ")) return null
        val encoded = header.removePrefix("Nostr ")
        val decoded = if (requireLegacyBase64With400) {
            if (encoded.length % 4 != 0 || encoded.any { it == '-' || it == '_' }) return null
            runCatching { Base64.getDecoder().decode(encoded).decodeToString() }.getOrNull() ?: return null
        } else {
            if (encoded.any { it == '=' || it == '+' || it == '/' }) return null
            runCatching { Base64.getUrlDecoder().decode(encoded).decodeToString() }.getOrNull() ?: return null
        }
        val event = NostrEvent.fromJson(decoded) ?: return null
        val now = nowSeconds()
        val servers = event.tagValues("server")
        val valid = event.kind == 24242 && event.verify() && event.createdAt <= now &&
            (event.tag("expiration")?.toLongOrNull() ?: 0) > now &&
            event.tag("t") == verb &&
            (servers.isEmpty() || request.url.host in servers) &&
            (hash == null || hash in event.tagValues("x"))
        if (valid) lastToken = event
        return event.takeIf { valid }
    }

    private fun authFailure(): MockResponse =
        if (requireLegacyBase64With400) response(400, "invalid base64 for auth event", "Content-Type" to "text/plain")
        else reason(401, "bad token")

    private fun preflight(request: RecordedRequest): MockResponse {
        rejectUploadWith?.let { return reason(it, "preflight says no") }
        token(request, "upload", request.headers["X-SHA-256"]) ?: return authFailure()
        return response(200)
    }

    private fun upload(request: RecordedRequest, pathHash: String?): MockResponse {
        val bytes = request.body?.toByteArray() ?: ByteArray(0)
        val actual = sha256(bytes).toHex()
        token(request, "upload", pathHash ?: actual) ?: return authFailure()
        rejectUploadWith?.let { return reason(it, "rejected by test") }
        if (pathHash != null && pathHash != actual) return reason(409, "hash mismatch")
        return store(bytes, actual, request.headers["Content-Type"])
    }

    private fun store(bytes: ByteArray, hash: String, type: String?): MockResponse {
        val created = blobs.put(hash, bytes) == null
        val reported = if (lieAboutHash) "0".repeat(64) else hash
        return response(
            if (created) 201 else 200,
            """{"url":"$url/$reported.mp4","sha256":"$reported","size":${bytes.size},"type":"${type ?: "application/octet-stream"}","uploaded":${nowSeconds()}}""",
        )
    }

    private fun legacyMirror(request: RecordedRequest): MockResponse {
        val source = Regex("\"url\":\"([^\"]+)\"").find(request.body!!.utf8())?.groupValues?.get(1) ?: return response(400)
        val hash = BlossomUri.hashInUrl(source) ?: return response(400)
        return mirror(request, hash, listOf(source))
    }

    private fun mirror(request: RecordedRequest, hash: String, sources: List<String>): MockResponse {
        token(request, "upload", hash) ?: return reason(401, "bad token")
        rejectUploadWith?.let { return reason(it, "rejected by test") }
        val bytes = OkHttpClient().newCall(Request.Builder().url(sources.first()).build()).execute().use {
            if (!it.isSuccessful) return reason(502, "origin failed")
            it.body.bytes()
        }
        val actual = sha256(bytes).toHex()
        if (actual != hash) return reason(409, "hash mismatch")
        return store(bytes, actual, "video/mp4")
    }

    private fun list(request: RecordedRequest, pubkey: String): MockResponse {
        val token = token(request, "list", null) ?: return reason(401, "bad token")
        if (token.pubkey != pubkey) return reason(403, "not yours")
        val items = blobs.entries.joinToString(",") { (hash, bytes) ->
            """{"url":"$url/$hash.mp4","sha256":"$hash","size":${bytes.size},"type":"video/mp4","uploaded":1}"""
        }
        return response(200, "[$items]")
    }

    private fun delete(request: RecordedRequest, hash: String): MockResponse {
        token(request, "delete", hash) ?: return reason(401, "bad token")
        return if (blobs.remove(hash) != null) response(204) else response(404)
    }

    private fun get(request: RecordedRequest, hash: String): MockResponse {
        val bytes = blobs[hash] ?: return response(404)
        val range = request.headers["Range"]?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull()
        val headers = Headers.Builder().add("Content-Type", "video/mp4").add("Accept-Ranges", "bytes")
        val builder = MockResponse.Builder()
        if (request.method == "HEAD") {
            return builder.code(200).headers(headers.build()).addHeader("Content-Length", bytes.size.toString()).build()
        }
        val from = range?.takeIf { it in 0 until bytes.size }
        if (from != null) headers.add("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}")
        return builder.code(if (from != null) 206 else 200).headers(headers.build())
            .body(Buffer().write(bytes, from ?: 0, bytes.size - (from ?: 0))).build()
    }

    override fun close() = server.close()
}
