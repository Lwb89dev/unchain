package app.unchain.engine.downloader

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.sha256
import app.unchain.core.common.toHex
import app.unchain.core.model.AppSettings
import app.unchain.core.model.BlobCopy
import app.unchain.core.model.PublicationRecord
import app.unchain.core.model.PublicationStore
import app.unchain.core.model.SignerProvider
import app.unchain.core.network.HttpClients
import app.unchain.core.network.Throttle
import app.unchain.protocol.blossom.FakeBlossomServer
import app.unchain.protocol.blossom.HttpBlossomClient
import app.unchain.protocol.nostr.MediaAttachment
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.Provenance
import app.unchain.protocol.nostr.PublicationDraft
import app.unchain.protocol.nostr.PublicationType
import app.unchain.protocol.nostr.UnsignedEvent
import app.unchain.protocol.nostr.crypto.KeyPair
import app.unchain.protocol.nostr.relay.Filter
import app.unchain.protocol.nostr.relay.NostrRelayClient
import app.unchain.protocol.nostr.relay.RelayAck
import app.unchain.protocol.nostr.relay.RelayAuthenticator
import app.unchain.protocol.nostr.relay.RelaySocket
import app.unchain.protocol.nostr.signer.LocalKeySigner
import app.unchain.protocol.nostr.signer.NostrSigner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private class ListRelays(var stored: List<NostrEvent> = emptyList(), var accept: Boolean = true) : NostrRelayClient {
    val published = mutableListOf<NostrEvent>()

    override suspend fun publish(event: NostrEvent, relays: Collection<String>, auth: RelayAuthenticator?): List<RelayAck> {
        published.add(event)
        return relays.map { RelayAck(it, accept, if (accept) "" else "blocked") }
    }

    override suspend fun query(filters: List<Filter>, relays: Collection<String>, timeoutMillis: Long, auth: RelayAuthenticator?) = stored

    override fun open(relay: String): RelaySocket = error("not used")
}

class NostrServicesTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val keys = KeyPair.generate()
    private val signers = object : SignerProvider {
        var signatures = 0
        override suspend fun signer(pubkey: String): NostrSigner = object : NostrSigner by LocalKeySigner(keys) {
            override suspend fun sign(event: UnsignedEvent): NostrEvent {
                signatures++
                return keys.sign(event)
            }
        }
    }
    private val relays = ListRelays()
    private val records = mutableListOf<PublicationRecord>()
    private val publications = object : PublicationStore {
        override fun observe(sha256: String) = MutableStateFlow(records.toList())
        override suspend fun save(record: PublicationRecord): Long {
            records.add(record)
            return records.size.toLong()
        }
    }
    private val blobs = MemoryBlobs()
    private val library = MemoryLibrary()
    private val accounts = MemoryAccounts()

    private val data = ByteArray(5_000) { (it * 7).toByte() }
    private val hash = sha256(data).toHex()

    private fun manager(): DefaultBlossomManager {
        val clients = HttpClients({ AppSettings() }, "test")
        val client = HttpBlossomClient { clients.trusted() }
        return DefaultBlossomManager(
            client, signers, blobs, accounts, library, TempStorage(folder.root), UploadCoordinator(client, signers),
            BlossomDownloadEngine(clients, Throttle({ 0 })) { emptyList() }, relays,
        ) { folder.root.resolve("tmp") }
    }

    private fun draft() = PublicationDraft(
        type = PublicationType.NOTE,
        text = "look",
        title = "Title",
        media = MediaAttachment("https://cdn.example.org/$hash.mp4", sha256 = hash, mime = "video/mp4", size = 5_000),
        provenance = Provenance(originalAuthor = "Someone Else", originalUrl = "https://example.org/v"),
    )

    @Test
    fun publishingRecordsAcksAndRepublishingNeedsNoSignature() = runBlocking {
        val manager = DefaultPublicationManager(signers, relays, publications)
        relays.accept = false
        val first = manager.publish(draft(), keys.publicKeyHex, listOf("wss://relay.example.org"))
        assertEquals(false, first.accepted)
        assertEquals(listOf("wss://relay.example.org"), records.single().rejected)
        assertEquals(hash, records.single().sha256)

        relays.accept = true
        val again = manager.republish(first.event, listOf("wss://relay.example.org"))
        assertTrue(again.accepted)
        assertEquals(1, signers.signatures)
        assertEquals(hash, records.last().sha256)
    }

    @Test
    fun publishingNeedsARelayAndTheRightIdentity() {
        val manager = DefaultPublicationManager(signers, relays, publications)
        val noRelay = assertThrows(UnchainException::class.java) {
            runBlocking { manager.publish(draft(), keys.publicKeyHex, listOf("http://not-a-relay")) }
        }
        assertEquals(ErrorCode.NO_SERVER, noRelay.code)
        val wrongIdentity = assertThrows(UnchainException::class.java) {
            runBlocking { manager.publish(draft(), "0".repeat(64), listOf("wss://relay.example.org")) }
        }
        assertEquals(ErrorCode.SIGNER_UNAVAILABLE, wrongIdentity.code)
        assertTrue(relays.published.isEmpty())
    }

    @Test
    fun listsVerifiesMirrorsAndDeletes() = runBlocking {
        FakeBlossomServer().use { first ->
            FakeBlossomServer().use { second ->
                val manager = manager()
                first.blobs[hash] = data
                // A record the server no longer has is dropped by a complete listing.
                blobs.save(BlobCopy("1".repeat(64), first.url, "x", 1, "video/mp4", 0, keys.publicKeyHex))

                assertEquals(listOf(hash), manager.list(first.url, keys.publicKeyHex).map { it.sha256 })
                assertEquals(listOf(hash), blobs.copies.map { it.sha256 })

                val mirrored = manager.mirror(blobs.copies.single(), second.url)
                assertTrue(data.contentEquals(second.blobs[hash]))
                assertEquals(second.url, mirrored.server)
                assertEquals(2, blobs.copies.size)

                manager.delete(first.url, hash, keys.publicKeyHex)
                assertTrue(!first.blobs.containsKey(hash))
                // The other copy is untouched.
                assertTrue(second.blobs.containsKey(hash))
                assertEquals(listOf(second.url), blobs.copies.map { it.server })
                assertEquals(listOf(hash), first.lastToken!!.tagValues("x"))

                second.blobs.clear()
                assertEquals(false, manager.verify(blobs.copies.single()))
                assertTrue(blobs.copies.isEmpty())
            }
        }
    }

    @Test
    fun publishingTheServerListKeepsForeignTagsAndReadsItBack() = runBlocking {
        val manager = manager()
        relays.stored = listOf(
            keys.sign(
                UnsignedEvent(10063, "", listOf(listOf("server", "https://old.example.org"), listOf("client", "other-app"))),
            ),
        )
        assertEquals(listOf("https://old.example.org"), manager.publishedServers(keys.publicKeyHex))
        val result = manager.publishServers(keys.publicKeyHex, listOf("https://new.example.org/"))
        assertEquals(listOf("https://new.example.org"), result.event.tagValues("server"))
        assertEquals("other-app", result.event.tag("client"))
    }
}
