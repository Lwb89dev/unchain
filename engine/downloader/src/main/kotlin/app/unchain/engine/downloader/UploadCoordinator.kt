package app.unchain.engine.downloader

import app.unchain.core.common.AppLog
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.MimeTypes
import app.unchain.core.common.UnchainException
import app.unchain.core.common.UrlPolicy
import app.unchain.core.model.BlobCopy
import app.unchain.core.model.SignerProvider
import app.unchain.core.model.TaskState
import app.unchain.core.model.UploadPolicy
import app.unchain.core.network.Throttle
import app.unchain.protocol.blossom.BlobSource
import app.unchain.protocol.blossom.BlossomAuth
import app.unchain.protocol.blossom.BlossomClient
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.nowSeconds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream

data class UploadRequest(
    val sha256: String,
    val source: BlobSource,
    val mime: String,
    val fileName: String,
    val ownerPubkey: String,
    /** Ordered: the first one is the primary server. */
    val servers: List<String>,
    val policy: UploadPolicy,
    /** Servers that already confirmed this blob in an earlier attempt. */
    val done: Set<String> = emptySet(),
)

data class UploadOutcome(val copies: List<BlobCopy>, val failures: Map<String, UnchainException>)

interface UploadListener {
    suspend fun onState(state: TaskState, server: String) {}
    fun onProgress(sent: Long, total: Long) {}

    /** Called as soon as a server's copy is verified, so it survives a later failure. */
    suspend fun onCopy(copy: BlobCopy) {}
}

/**
 * Puts one file on the chosen servers: look first, ask whether it would be accepted, sign a
 * narrowly scoped token, stream the bytes, then check that the server really has them.
 */
class UploadCoordinator(
    private val blossom: BlossomClient,
    private val signers: SignerProvider,
    private val throttle: Throttle? = null,
) {
    fun targets(servers: List<String>, policy: UploadPolicy): List<String> = when (policy) {
        UploadPolicy.PRIMARY_ONLY -> servers.take(1)
        UploadPolicy.PRIMARY_AND_BACKUP -> servers.take(2)
        UploadPolicy.ALL_SERVERS, UploadPolicy.MANUAL, UploadPolicy.FAILOVER -> servers
    }.distinct()

    suspend fun upload(request: UploadRequest, listener: UploadListener = object : UploadListener {}): UploadOutcome {
        val targets = targets(request.servers, request.policy)
        if (targets.isEmpty()) throw UnchainException(ErrorCode.NO_SERVER)
        val copies = mutableListOf<BlobCopy>()
        val failures = linkedMapOf<String, UnchainException>()
        val failover = request.policy == UploadPolicy.FAILOVER
        for (server in targets) {
            if (server in request.done) {
                if (failover) break
                continue
            }
            try {
                val copy = toServer(server, request, copies.firstOrNull()?.url, listener)
                listener.onCopy(copy)
                copies.add(copy)
                if (failover) break
            } catch (error: UnchainException) {
                currentCoroutineContext().ensureActive()
                // A refusal by the user, or no signer at all, concerns every server alike.
                if (error.code in SIGNER_ERRORS) throw error
                failures[server] = error
                AppLog.w("Upload", "upload to ${UrlPolicy.hostOf(server)} failed: ${error.message}")
            }
        }
        val primaryFailed = !failover && targets.first() in failures
        val nothingStored = copies.isEmpty() && targets.none { it in request.done }
        if (primaryFailed || nothingStored) throw failures.values.first()
        return UploadOutcome(copies, failures)
    }

    private suspend fun toServer(server: String, request: UploadRequest, existingUrl: String?, listener: UploadListener): BlobCopy {
        listener.onState(TaskState.VERIFYING, server)
        val present = blossom.head(server, request.sha256)
        if (present != null && (present.size == null || present.size == request.source.length)) {
            return copy(server, canonicalUrl(server, request), request)
        }

        val token = sign(server, request, listener)
        // Another of our servers already has it: let the two talk to each other if they can.
        if (existingUrl != null) {
            listener.onState(TaskState.UPLOADING, server)
            blossom.mirror(server, request.sha256, listOf(existingUrl), token)?.let { blob ->
                return confirm(server, blob.url, request, listener)
            }
        }
        blossom.preflight(server, request.sha256, request.source.length, request.mime, token)
        listener.onState(TaskState.UPLOADING, server)
        val total = request.source.length
        var counted = 0L
        val blob = blossom.upload(server, throttled(request.source), request.sha256, request.mime, token) { sent ->
            counted = sent
            listener.onProgress(counted, total)
        }
        return confirm(server, blob.url, request, listener)
    }

    private suspend fun sign(server: String, request: UploadRequest, listener: UploadListener): NostrEvent {
        listener.onState(TaskState.AWAITING_SIGNATURE, server)
        val signer = signers.signer(request.ownerPubkey)
        val token = signer.sign(
            BlossomAuth.token(
                verb = BlossomAuth.Verb.UPLOAD,
                server = server,
                sha256 = request.sha256,
                description = "Upload ${request.fileName} to ${UrlPolicy.hostOf(server)}",
                lifetimeSeconds = BlossomAuth.lifetimeFor(request.source.length),
            ),
        )
        if (token.pubkey != request.ownerPubkey) {
            throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "the signer answered with a different identity")
        }
        return token
    }

    private suspend fun confirm(server: String, url: String, request: UploadRequest, listener: UploadListener): BlobCopy {
        listener.onState(TaskState.VERIFYING, server)
        val head = blossom.head(server, request.sha256)
            ?: throw UnchainException(ErrorCode.HASH_MISMATCH, "${UrlPolicy.hostOf(server)} accepted the upload but does not have the blob")
        if (head.size != null && head.size != request.source.length) {
            throw UnchainException(ErrorCode.HASH_MISMATCH, "${UrlPolicy.hostOf(server)} holds ${head.size} bytes, expected ${request.source.length}")
        }
        return copy(server, url, request)
    }

    private fun canonicalUrl(server: String, request: UploadRequest): String {
        val extension = MimeTypes.extensionFor(request.mime)
        return "$server/${request.sha256}" + extension?.let { ".$it" }.orEmpty()
    }

    private fun copy(server: String, url: String, request: UploadRequest): BlobCopy {
        val now = nowSeconds()
        return BlobCopy(
            sha256 = request.sha256,
            server = server,
            url = url,
            size = request.source.length,
            mime = request.mime,
            uploadedAt = now,
            ownerPubkey = request.ownerPubkey,
            verifiedAt = now,
            fileName = request.fileName,
        )
    }

    private fun throttled(source: BlobSource): BlobSource {
        val limiter = throttle ?: return source
        return object : BlobSource {
            override val length = source.length
            override fun open(): InputStream = object : java.io.FilterInputStream(source.open()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (it > 0) limiter.consume(it) }
            }
        }
    }

    private companion object {
        val SIGNER_ERRORS = setOf(
            ErrorCode.SIGNATURE_REJECTED, ErrorCode.SIGNATURE_TIMEOUT, ErrorCode.SIGNER_UNAVAILABLE, ErrorCode.NOT_LOGGED_IN,
        )
    }
}
