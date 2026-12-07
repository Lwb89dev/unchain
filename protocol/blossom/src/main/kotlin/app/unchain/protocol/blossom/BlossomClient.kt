package app.unchain.protocol.blossom

import app.unchain.core.common.AppLog
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.MimeTypes
import app.unchain.core.common.Redactor
import app.unchain.core.common.UnchainException
import app.unchain.core.common.asUnchain
import app.unchain.core.common.await
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.NostrJson
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink

data class BlobHead(val size: Long?, val type: String?, val acceptsRanges: Boolean, val sunset: String?)

interface BlossomClient {
    suspend fun capabilities(server: String): ServerCapabilities

    /** `HEAD /<sha256>`: null when the server does not have the blob. */
    suspend fun head(server: String, sha256: String): BlobHead?

    /** BUD-06. Throws with the reason when the server would refuse the upload. */
    suspend fun preflight(server: String, sha256: String, size: Long, mime: String, auth: NostrEvent?)

    suspend fun upload(
        server: String,
        source: BlobSource,
        sha256: String,
        mime: String,
        auth: NostrEvent?,
        onProgress: (Long) -> Unit = {},
    ): BlobDescriptor

    /** Server-to-server copy. Null when the server cannot mirror, so the caller uploads instead. */
    suspend fun mirror(server: String, sha256: String, sources: List<String>, auth: NostrEvent?): BlobDescriptor?

    suspend fun list(server: String, pubkey: String, auth: NostrEvent?, cursor: String? = null, limit: Int = 100): List<BlobDescriptor>

    suspend fun delete(server: String, sha256: String, auth: NostrEvent?)
}

/**
 * HTTP implementation of the BUDs. Redirects are never followed for authenticated requests, so a
 * token cannot be carried to another host, and a server's answer is checked against the hash we
 * computed ourselves before it is believed.
 */
class HttpBlossomClient(private val client: () -> OkHttpClient) : BlossomClient {

    private val capabilityCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, ServerCapabilities>>()
    private val prefersLegacyAuth = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun strictClient(): OkHttpClient = client().newBuilder().followRedirects(false).followSslRedirects(false).build()

    /** Uploads can legitimately take hours; only a stalled socket should end them. */
    private fun transferClient(): OkHttpClient =
        strictClient().newBuilder().callTimeout(0, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS).readTimeout(300, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).build()

    private fun url(server: String, path: String): String = server.trimEnd('/') + "/" + path

    /**
     * Answers are handled on the IO dispatcher: reading a body is network work, which Android
     * forbids on the main thread, and screens call this client directly.
     */
    private suspend fun <T> execute(request: Request, http: OkHttpClient = strictClient(), handle: (Response) -> T): T =
        try {
            withContext(Dispatchers.IO) { http.newCall(request).await().use(handle) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: UnchainException) {
            throw error
        } catch (error: IOException) {
            val mapped = error.asUnchain()
            val code = if (mapped.code == ErrorCode.NETWORK) ErrorCode.SERVER_UNAVAILABLE else mapped.code
            throw UnchainException(code, "${request.url.host}: ${error.message}", error)
        }

    private fun failure(response: Response): UnchainException {
        val headerReason = response.header("X-Reason")?.take(300)?.takeIf { it.isNotBlank() }
        val bodyReason = if (headerReason == null && response.request.method != "HEAD") {
            val contentType = response.header("Content-Type").orEmpty()
            if (contentType.isEmpty() || contentType.startsWith("text/", ignoreCase = true)) {
                runCatching { response.peekBody(300).string().trim().take(300) }.getOrNull()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        } else {
            null
        }
        val reason = (headerReason ?: bodyReason)?.let(Redactor::redact)
        val code = when (response.code) {
            401 -> ErrorCode.UNAUTHORIZED
            402 -> ErrorCode.PAYMENT_REQUIRED
            403 -> ErrorCode.FORBIDDEN
            404 -> ErrorCode.NOT_FOUND
            409 -> ErrorCode.HASH_MISMATCH
            413 -> ErrorCode.TOO_LARGE
            415 -> ErrorCode.MIME_UNSUPPORTED
            429 -> ErrorCode.RATE_LIMITED
            507 -> ErrorCode.QUOTA_EXCEEDED
            in 500..599 -> ErrorCode.SERVER_UNAVAILABLE
            else -> ErrorCode.SERVER_INCOMPATIBLE
        }
        val detail = buildString {
            append(response.request.url.host).append(": HTTP ").append(response.code)
            reason?.let { append(" — ").append(it) }
        }
        return UnchainException(code, detail, retryAfterSeconds = response.header("Retry-After")?.toLongOrNull())
    }

    override suspend fun capabilities(server: String): ServerCapabilities {
        capabilityCache[server]?.let { (time, value) -> if (System.currentTimeMillis() - time < CACHE_MILLIS) return value }
        val blob = allowed(server, PROBE_HASH)
        val upload = allowed(server, "upload")
        val mirror = allowed(server, "mirror")
        val list = allowed(server, "list/$PROBE_HASH")
        val media = allowed(server, "media")
        val answers = blob != null || upload != null
        val result = ServerCapabilities(
            answersOptions = answers,
            pathUpload = blob?.contains("PUT") == true,
            // A server that predates feature discovery speaks BUD-02, so assume the legacy endpoint.
            legacyUpload = upload?.contains("PUT") ?: true,
            preflight = upload?.contains("HEAD") ?: true,
            pathMirror = blob?.contains("POST") == true,
            legacyMirror = mirror?.contains("PUT") ?: true,
            delete = blob?.contains("DELETE") ?: true,
            list = list?.contains("GET") ?: true,
            media = media?.contains("PUT") == true,
        )
        capabilityCache[server] = System.currentTimeMillis() to result
        return result
    }

    /** Methods present in both `Allow` and `Access-Control-Allow-Methods`; null if undiscoverable. */
    private suspend fun allowed(server: String, path: String): Set<String>? {
        val request = Request.Builder().url(url(server, path)).method("OPTIONS", null).build()
        return execute(request) { response ->
            if (!response.isSuccessful) return@execute null
            fun methods(name: String) = response.header(name)?.split(',')?.map { it.trim().uppercase() }?.filter { it.isNotEmpty() }?.toSet()
            val allow = methods("Allow")
            val cors = methods("Access-Control-Allow-Methods")
            // Older servers send only the CORS header, often as a blanket list: not evidence.
            if (allow == null || cors == null) null else if ("*" in cors) allow else allow.intersect(cors)
        }
    }

    override suspend fun head(server: String, sha256: String): BlobHead? {
        val request = Request.Builder().url(url(server, sha256)).head().build()
        // Reading may redirect to a CDN (BUD-01); no credentials travel with this request.
        return execute(request, client()) { response ->
            when {
                response.isSuccessful -> BlobHead(
                    size = response.header("Content-Length")?.toLongOrNull(),
                    type = response.header("Content-Type"),
                    acceptsRanges = response.header("Accept-Ranges") == "bytes",
                    sunset = response.header("Sunset"),
                )
                response.code == 404 || response.code == 410 -> null
                else -> throw failure(response)
            }
        }
    }

    override suspend fun preflight(server: String, sha256: String, size: Long, mime: String, auth: NostrEvent?) {
        if (!capabilities(server).preflight) return
        withAuthEncodings(server, auth) { header ->
            val request = Request.Builder().url(url(server, "upload")).head()
                .header("X-SHA-256", sha256)
                .header("X-Content-Length", size.toString())
                .header("X-Content-Type", mime)
                .apply { header?.let { header("Authorization", it) } }
                .build()
            execute(request) { response ->
                // Not implementing the check is not a refusal.
                if (!response.isSuccessful && response.code !in listOf(404, 405, 501)) throw failure(response)
            }
        }
    }

    override suspend fun upload(
        server: String,
        source: BlobSource,
        sha256: String,
        mime: String,
        auth: NostrEvent?,
        onProgress: (Long) -> Unit,
    ): BlobDescriptor {
        val capabilities = capabilities(server)
        val paths = if (capabilities.pathUpload) listOf(sha256, "upload") else listOf("upload", sha256)
        var incompatible: UnchainException? = null
        for (path in paths) {
            try {
                return withAuthEncodings(server, auth) { header -> put(server, path, source, sha256, mime, header, onProgress) }
            } catch (error: UnchainException) {
                // Only "this endpoint does not exist" justifies trying the other protocol revision.
                if (error.code != ErrorCode.NOT_FOUND && error.code != ErrorCode.SERVER_INCOMPATIBLE) throw error
                incompatible = error
            }
        }
        throw UnchainException(ErrorCode.SERVER_INCOMPATIBLE, incompatible?.message)
    }

    private suspend fun put(
        server: String,
        path: String,
        source: BlobSource,
        sha256: String,
        mime: String,
        authorization: String?,
        onProgress: (Long) -> Unit,
    ): BlobDescriptor {
        val request = Request.Builder().url(url(server, path))
            .put(StreamingBody(source, mime, onProgress))
            .header("X-SHA-256", sha256)
            .apply { authorization?.let { header("Authorization", it) } }
            .build()
        return execute(request, transferClient()) { response ->
            if (!response.isSuccessful) throw failure(response)
            verified(server, descriptorFrom(response), sha256, source.length, mime)
        }
    }

    /**
     * Tries the preferred auth encoding (BUD-11 unpadded base64url by default) and falls back to
     * standard padded Base64 when a server rejects the header with 401 or 400 (as Primal and several
     * BUD-02 servers do). Successful fallbacks are cached per server so large uploads succeed first try.
     */
    private suspend fun <T> withAuthEncodings(server: String, auth: NostrEvent?, block: suspend (String?) -> T): T {
        if (auth == null) return block(null)
        val firstLegacy = server in prefersLegacyAuth
        return try {
            block(BlossomAuth.header(auth, legacy = firstLegacy))
        } catch (error: UnchainException) {
            if (error.code != ErrorCode.UNAUTHORIZED && error.code != ErrorCode.SERVER_INCOMPATIBLE) throw error
            try {
                val alternate = !firstLegacy
                val result = block(BlossomAuth.header(auth, legacy = alternate))
                if (alternate) prefersLegacyAuth.add(server) else prefersLegacyAuth.remove(server)
                result
            } catch (_: UnchainException) {
                throw error
            }
        }
    }

    override suspend fun mirror(server: String, sha256: String, sources: List<String>, auth: NostrEvent?): BlobDescriptor? {
        val urls = sources.filter { it.toHttpUrlOrNull() != null }
        if (urls.isEmpty()) return null
        val capabilities = capabilities(server)
        val attempts = buildList {
            if (capabilities.pathMirror) {
                add(
                    Request.Builder().url(url(server, sha256))
                        .post(urls.joinToString("\n").toRequestBody("text/plain; charset=utf-8".toMediaTypeOrNull())),
                )
            }
            if (capabilities.legacyMirror) {
                val body = JsonObject(mapOf("url" to JsonPrimitive(urls.first()))).toString()
                add(Request.Builder().url(url(server, "mirror")).put(body.toRequestBody("application/json".toMediaTypeOrNull())))
            }
        }
        for (builder in attempts) {
            try {
                return withAuthEncodings(server, auth) { header ->
                    header?.let { builder.header("Authorization", it) }
                    execute(builder.build(), transferClient()) { response ->
                        if (!response.isSuccessful) throw failure(response)
                        verified(server, descriptorFrom(response), sha256, null, null)
                    }
                }
            } catch (error: UnchainException) {
                when (error.code) {
                    // The server cannot do it (or cannot reach the source): try the next way.
                    ErrorCode.NOT_FOUND, ErrorCode.SERVER_INCOMPATIBLE, ErrorCode.SERVER_UNAVAILABLE ->
                        AppLog.i("Blossom", "mirror not available: ${error.message}")
                    else -> throw error
                }
            }
        }
        return null
    }

    override suspend fun list(server: String, pubkey: String, auth: NostrEvent?, cursor: String?, limit: Int): List<BlobDescriptor> {
        val target = url(server, "list/$pubkey").toHttpUrlOrNull()
            ?: throw UnchainException(ErrorCode.INVALID_URL, server)
        val httpUrl = target.newBuilder().addQueryParameter("limit", limit.toString())
            .apply { cursor?.let { addQueryParameter("cursor", it) } }.build()
        return withAuthEncodings(server, auth) { header ->
            val request = Request.Builder().url(httpUrl).apply { header?.let { header("Authorization", it) } }.build()
            execute(request) { response ->
                if (response.code == 404 || response.code == 405 || response.code == 501) {
                    throw UnchainException(ErrorCode.SERVER_INCOMPATIBLE, "this server does not offer blob listing")
                }
                if (!response.isSuccessful) throw failure(response)
                val array = parse(response) as? JsonArray
                    ?: throw UnchainException(ErrorCode.SERVER_INCOMPATIBLE, "list did not return an array")
                array.mapNotNull { descriptor(it) }
            }
        }
    }

    override suspend fun delete(server: String, sha256: String, auth: NostrEvent?) {
        withAuthEncodings(server, auth) { header ->
            val request = Request.Builder().url(url(server, sha256)).delete()
                .apply { header?.let { header("Authorization", it) } }.build()
            execute(request) { response -> if (!response.isSuccessful) throw failure(response) }
        }
    }

    private fun parse(response: Response): JsonElement? =
        runCatching { NostrJson.parseToJsonElement(response.peekBody(MAX_JSON).string()) }.getOrNull()

    private fun descriptorFrom(response: Response): BlobDescriptor =
        parse(response)?.let(::descriptor)
            ?: throw UnchainException(ErrorCode.SERVER_INCOMPATIBLE, "${response.request.url.host}: no blob descriptor in the answer")

    private fun descriptor(element: JsonElement): BlobDescriptor? {
        val json = element as? JsonObject ?: return null
        fun text(key: String) = (json[key] as? JsonPrimitive)?.contentOrNull
        val url = text("url")?.takeIf { it.length < 4_000 && it.toHttpUrlOrNull() != null } ?: return null
        val sha = text("sha256")?.lowercase() ?: return null
        val size = text("size")?.toLongOrNull() ?: return null
        return BlobDescriptor(url, sha, size, text("type")?.take(100), text("uploaded")?.toLongOrNull())
    }

    private fun verified(server: String, blob: BlobDescriptor, sha256: String, size: Long?, mime: String?): BlobDescriptor {
        if (blob.sha256 != sha256) {
            throw UnchainException(ErrorCode.HASH_MISMATCH, "$server stored ${blob.sha256}, expected $sha256")
        }
        if (size != null && blob.size != size) {
            throw UnchainException(ErrorCode.HASH_MISMATCH, "$server stored ${blob.size} bytes, expected $size")
        }
        // The published link must name the blob by hash; build the canonical one otherwise.
        val link = if (BlossomUri.hashInUrl(blob.url) == sha256) {
            blob.url
        } else {
            val extension = MimeTypes.extensionFor(mime ?: blob.type.orEmpty())
            url(server, sha256 + extension?.let { ".$it" }.orEmpty())
        }
        return blob.copy(url = link)
    }

    private class StreamingBody(
        private val source: BlobSource,
        private val mime: String,
        private val onProgress: (Long) -> Unit,
    ) : RequestBody() {
        override fun contentType() = mime.toMediaTypeOrNull()
        override fun contentLength() = source.length
        override fun isOneShot() = true

        override fun writeTo(sink: BufferedSink) {
            val buffer = ByteArray(64 * 1024)
            var sent = 0L
            source.open().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    sink.write(buffer, 0, read)
                    sent += read
                    onProgress(sent)
                }
            }
            if (sent != source.length) throw IOException("the file changed while it was being uploaded")
        }
    }

    private companion object {
        const val PROBE_HASH = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        const val CACHE_MILLIS = 10 * 60 * 1000L
        const val MAX_JSON = 4L * 1024 * 1024
    }
}
