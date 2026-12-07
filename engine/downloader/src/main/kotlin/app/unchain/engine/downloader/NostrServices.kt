package app.unchain.engine.downloader

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.MimeTypes
import app.unchain.core.common.Sha256
import app.unchain.core.common.UnchainException
import app.unchain.core.common.UrlPolicy
import app.unchain.core.common.asUnchain
import app.unchain.core.model.AccountRepository
import app.unchain.core.model.BlobCopy
import app.unchain.core.model.BlobRepository
import app.unchain.core.model.BlossomManager
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.EngineRequest
import app.unchain.core.model.LibraryRepository
import app.unchain.core.model.PublicationManager
import app.unchain.core.model.PublicationRecord
import app.unchain.core.model.PublicationResult
import app.unchain.core.model.PublicationStore
import app.unchain.core.model.ServerCheck
import app.unchain.core.model.SignerProvider
import app.unchain.core.model.StorageRepository
import app.unchain.core.model.UploadPolicy
import app.unchain.protocol.blossom.BlobDescriptor
import app.unchain.protocol.blossom.BlossomAuth
import app.unchain.protocol.blossom.BlossomClient
import app.unchain.protocol.blossom.FileBlobSource
import app.unchain.protocol.blossom.UserServerList
import app.unchain.protocol.nostr.DefaultRelays
import app.unchain.protocol.nostr.Kinds
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.PublicationBuilder
import app.unchain.protocol.nostr.PublicationDraft
import app.unchain.protocol.nostr.nowSeconds
import app.unchain.protocol.nostr.relay.Filter
import app.unchain.protocol.nostr.relay.NostrRelayClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.io.File

class DefaultPublicationManager(
    private val signers: SignerProvider,
    private val relays: NostrRelayClient,
    private val publications: PublicationStore,
) : PublicationManager {

    override suspend fun publish(draft: PublicationDraft, ownerPubkey: String, relays: List<String>): PublicationResult {
        val targets = targets(relays)
        val event = signers.signer(ownerPubkey).sign(PublicationBuilder.build(draft))
        if (event.pubkey != ownerPubkey) throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "signed by a different identity")
        return send(event, targets, draft.media.sha256)
    }

    override suspend fun republish(event: NostrEvent, relays: List<String>): PublicationResult {
        // The media hash is in the event itself: `x` tag or the imeta field.
        val sha256 = event.tag("x") ?: event.tags.filter { it.firstOrNull() == "imeta" }.flatten()
            .firstOrNull { it.startsWith("x ") }?.removePrefix("x ").orEmpty()
        return send(event, targets(relays), sha256)
    }

    private fun targets(relays: List<String>): List<String> =
        relays.mapNotNull(UrlPolicy::normalizeRelay).distinct()
            .ifEmpty { throw UnchainException(ErrorCode.NO_SERVER, "no relay selected") }

    private suspend fun send(event: NostrEvent, targets: List<String>, sha256: String): PublicationResult {
        val acks = relays.publish(event, targets)
        publications.save(
            PublicationRecord(
                sha256 = sha256,
                eventId = event.id,
                kind = event.kind,
                pubkey = event.pubkey,
                createdAt = event.createdAt,
                // Kept even when every relay refused, so it can be sent again without re-signing.
                eventJson = event.toJson(),
                accepted = acks.filter { it.accepted }.map { it.relay },
                rejected = acks.filterNot { it.accepted }.map { it.relay },
            ),
        )
        return PublicationResult(event, acks)
    }
}

class DefaultBlossomManager(
    private val blossom: BlossomClient,
    private val signers: SignerProvider,
    private val blobs: BlobRepository,
    private val accounts: AccountRepository,
    private val library: LibraryRepository,
    private val storage: StorageRepository,
    private val uploader: UploadCoordinator,
    private val downloader: BlossomDownloadEngine,
    private val relays: NostrRelayClient,
    /** A private directory for temporary files. */
    private val temporary: () -> File,
) : BlossomManager {

    override suspend fun test(server: String): ServerCheck = try {
        val url = UrlPolicy.normalizeServer(server) ?: throw UnchainException(ErrorCode.INVALID_URL, server)
        // A HEAD of a hash nobody has tells us the server answers like a Blossom server.
        blossom.head(url, "0".repeat(64))
        ServerCheck(true, blossom.capabilities(url), null)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        ServerCheck(false, null, error.asUnchain().message)
    }

    private suspend fun token(verb: BlossomAuth.Verb, server: String, owner: String, sha256: String?, description: String): NostrEvent {
        val token = signers.signer(owner).sign(BlossomAuth.token(verb, server, sha256, description, TOKEN_SECONDS))
        if (token.pubkey != owner) throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "signed by a different identity")
        return token
    }

    override suspend fun list(server: String, ownerPubkey: String): List<BlobDescriptor> {
        val host = UrlPolicy.hostOf(server)
        // Most servers list without credentials: only ask the signer when one insists.
        var auth: NostrEvent? = null
        suspend fun page(cursor: String?): List<BlobDescriptor> = try {
            blossom.list(server, ownerPubkey, auth, cursor, PAGE)
        } catch (error: UnchainException) {
            if (auth != null || error.code != ErrorCode.UNAUTHORIZED) throw error
            auth = token(BlossomAuth.Verb.LIST, server, ownerPubkey, null, "List my files on $host")
            blossom.list(server, ownerPubkey, auth, cursor, PAGE)
        }

        val all = LinkedHashMap<String, BlobDescriptor>()
        var cursor: String? = null
        var complete = false
        while (all.size < MAX_LISTED) {
            val batch = page(cursor)
            val before = all.size
            batch.forEach { all.putIfAbsent(it.sha256, it) }
            // A server that ignores the cursor repeats itself: stop.
            if (batch.size < PAGE || all.size == before) {
                complete = true
                break
            }
            cursor = batch.last().sha256
        }
        all.values.forEach { blob ->
            blobs.save(
                BlobCopy(
                    sha256 = blob.sha256, server = server, url = blob.url, size = blob.size,
                    mime = blob.type ?: "application/octet-stream", uploadedAt = blob.uploaded ?: 0,
                    ownerPubkey = ownerPubkey, verifiedAt = nowSeconds(),
                    fileName = library.findByHash(blob.sha256)?.fileName,
                ),
            )
        }
        if (complete) {
            blobs.observeAll().first().filter { it.server == server && it.ownerPubkey == ownerPubkey && it.sha256 !in all }
                .forEach { blobs.remove(it.sha256, server, ownerPubkey) }
        }
        return all.values.toList()
    }

    override suspend fun verify(copy: BlobCopy): Boolean {
        val head = blossom.head(copy.server, copy.sha256)
        val present = head != null && (head.size == null || head.size == copy.size)
        if (present) blobs.save(copy.copy(verifiedAt = nowSeconds())) else blobs.remove(copy.sha256, copy.server, copy.ownerPubkey)
        return present
    }

    override suspend fun delete(server: String, sha256: String, ownerPubkey: String) {
        val auth = token(
            BlossomAuth.Verb.DELETE, server, ownerPubkey, sha256,
            "Delete ${sha256.take(8)}… from ${UrlPolicy.hostOf(server)}",
        )
        blossom.delete(server, sha256, auth)
        blobs.remove(sha256, server, ownerPubkey)
    }

    private suspend fun upload(
        sha256: String,
        source: app.unchain.protocol.blossom.BlobSource,
        mime: String,
        name: String,
        owner: String,
        server: String,
    ): BlobCopy {
        val outcome = uploader.upload(
            UploadRequest(sha256, source, mime, name, owner, listOf(server), UploadPolicy.PRIMARY_ONLY),
        )
        return outcome.copies.first()
    }

    override suspend fun uploadImage(file: File, ownerPubkey: String, server: String): String {
        val digest = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Sha256.of(file) }
        val mime = MimeTypes.sniff(file)
        if (!mime.startsWith("image/")) throw UnchainException(ErrorCode.MIME_UNSUPPORTED, "not a picture")
        val copy = upload(digest.hex, FileBlobSource(file), mime, "thumbnail", ownerPubkey, server)
        return copy.url
    }

    override suspend fun mirror(copy: BlobCopy, targetServer: String): BlobCopy {
        val target = UrlPolicy.normalizeServer(targetServer) ?: throw UnchainException(ErrorCode.INVALID_URL, targetServer)
        if (blossom.head(target, copy.sha256) == null) {
            val auth = token(
                BlossomAuth.Verb.UPLOAD, target, copy.ownerPubkey, copy.sha256,
                "Mirror ${copy.sha256.take(8)}… to ${UrlPolicy.hostOf(target)}",
            )
            val mirrored = blossom.mirror(target, copy.sha256, listOf(copy.url), auth)
            if (mirrored == null) return reupload(copy, target)
        }
        val head = blossom.head(target, copy.sha256)
            ?: throw UnchainException(ErrorCode.HASH_MISMATCH, "the server does not have the blob after mirroring")
        if (head.size != null && head.size != copy.size) throw UnchainException(ErrorCode.HASH_MISMATCH, "the mirrored size differs")
        val extension = MimeTypes.extensionFor(copy.mime)?.let { ".$it" }.orEmpty()
        val result = copy.copy(server = target, url = "$target/${copy.sha256}$extension", uploadedAt = nowSeconds(), verifiedAt = nowSeconds())
        blobs.save(result)
        return result
    }

    /** For servers that cannot fetch from each other: pass the bytes through the device. */
    private suspend fun reupload(copy: BlobCopy, target: String): BlobCopy {
        val local = library.findByHash(copy.sha256)?.let { storage.source(it.location) }
        val directory = temporary().apply { mkdirs() }
        try {
            val source = local ?: FileBlobSource(
                downloader.download(
                    EngineRequest("blossom:${copy.sha256}.bin?xs=${copy.server}", DownloadOptions(), directory),
                ) {}.file,
            )
            val result = upload(copy.sha256, source, copy.mime, copy.fileName ?: copy.sha256.take(16), copy.ownerPubkey, target)
            blobs.save(result)
            return result
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun serverListEvent(ownerPubkey: String): NostrEvent? {
        val where = (accounts.relays(ownerPubkey).map { it.url } + DefaultRelays.BOOTSTRAP).distinct()
        return relays.query(listOf(Filter(authors = listOf(ownerPubkey), kinds = listOf(Kinds.BLOSSOM_SERVERS))), where)
            .filter { it.pubkey == ownerPubkey && it.kind == Kinds.BLOSSOM_SERVERS }
            .maxByOrNull { it.createdAt }
    }

    override suspend fun publishedServers(ownerPubkey: String): List<String>? =
        serverListEvent(ownerPubkey)?.let(UserServerList::parse)

    override suspend fun publishServers(ownerPubkey: String, servers: List<String>): PublicationResult {
        val list = servers.mapNotNull(UrlPolicy::normalizeServer).distinct()
        if (list.isEmpty()) throw UnchainException(ErrorCode.NO_SERVER, "there are no servers to publish")
        val previous = serverListEvent(ownerPubkey)
        val event = signers.signer(ownerPubkey).sign(UserServerList.build(list, previous))
        val written = accounts.relays(ownerPubkey).filter { it.write }.map { it.url }
        val targets = (written.ifEmpty { DefaultRelays.PUBLISH } + "wss://purplepag.es").distinct()
        return PublicationResult(event, relays.publish(event, targets))
    }

    private companion object {
        const val PAGE = 100
        const val MAX_LISTED = 5_000
        const val TOKEN_SECONDS = 5 * 60L
    }
}
