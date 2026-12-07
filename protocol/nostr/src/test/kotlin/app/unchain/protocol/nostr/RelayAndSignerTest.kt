package app.unchain.protocol.nostr

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.hexToBytes
import app.unchain.protocol.nostr.crypto.KeyPair
import app.unchain.protocol.nostr.crypto.Nip44
import app.unchain.protocol.nostr.relay.Filter
import app.unchain.protocol.nostr.relay.OkHttpRelayClient
import app.unchain.protocol.nostr.signer.BunkerUri
import app.unchain.protocol.nostr.signer.Nip46Login
import app.unchain.protocol.nostr.signer.Nip46Signer
import app.unchain.protocol.nostr.signer.Nip46Transport
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.int
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayAndSignerTest {

    private val http = OkHttpClient()
    private val client = OkHttpRelayClient { http }

    @Test
    fun publishReportsEveryRelay() = runBlocking {
        FakeRelay().use { relay ->
            val event = KeyPair.generate().sign(UnsignedEvent(1, "hello"))
            val acks = client.publish(event, listOf(relay.url, "ws://127.0.0.1:1"))
            assertEquals(listOf(true, false), acks.map { it.accepted })
            assertEquals(event, relay.stored.single())
        }
    }

    @Test
    fun authenticatesWhenTheRelayAsks() = runBlocking {
        FakeRelay(requireAuth = true).use { relay ->
            val keys = KeyPair.generate()
            val event = keys.sign(UnsignedEvent(1, "private relay"))
            assertTrue(!client.publish(event, listOf(relay.url)).single().accepted)
            assertTrue(client.publish(event, listOf(relay.url)) { keys.sign(it) }.single().accepted)
            val found = client.query(listOf(Filter(ids = listOf(event.id))), listOf(relay.url), auth = { keys.sign(it) })
            assertEquals(listOf(event), found)
        }
    }

    @Test
    fun queryDiscardsForgedEvents() = runBlocking {
        FakeRelay().use { relay ->
            val keys = KeyPair.generate()
            val good = keys.sign(UnsignedEvent(10063, "", listOf(listOf("server", "https://a.example"))))
            relay.stored.add(good)
            relay.stored.add(good.copy(id = "00".repeat(32)))
            relay.stored.add(good.copy(content = "tampered", createdAt = good.createdAt + 10))
            val found = client.query(listOf(Filter(authors = listOf(keys.publicKeyHex), kinds = listOf(10063))), listOf(relay.url))
            assertEquals(listOf(good), found)
        }
    }

    /** Plays a NIP-46 remote signer on the relay. */
    private fun bunker(relay: FakeRelay, signerKey: KeyPair, userKey: KeyPair, secret: String, reject: Boolean = false) {
        relay.onEvent = onEvent@{ event ->
            if (event.kind != Kinds.NOSTR_CONNECT || event.tag("p") != signerKey.publicKeyHex) return@onEvent
            val key = Nip44.conversationKey(signerKey.privateKey, event.pubkey.hexToBytes())
            val request = Json.parseToJsonElement(Nip44.decrypt(event.content, key)).jsonObject
            val params = request["params"]!!.jsonArray.map { it.jsonPrimitive.content }
            var error: String? = null
            val result = when (request["method"]!!.jsonPrimitive.content) {
                "connect" -> if (params[1] == secret) "ack" else null.also { error = "invalid secret" }
                "get_public_key" -> userKey.publicKeyHex
                "switch_relays" -> "null"
                "sign_event" -> if (reject) {
                    error = "user rejected"
                    null
                } else {
                    val template = Json.parseToJsonElement(params[0]).jsonObject
                    userKey.sign(
                        UnsignedEvent(
                            kind = template["kind"]!!.jsonPrimitive.int,
                            content = template["content"]!!.jsonPrimitive.content,
                            tags = template["tags"]!!.jsonArray.map { tag -> tag.jsonArray.map { it.jsonPrimitive.content } },
                            createdAt = template["created_at"]!!.jsonPrimitive.long,
                        ),
                    ).toJson()
                }
                else -> null.also { error = "unknown method" }
            }
            val response = buildJsonObject {
                put("id", request["id"] as JsonPrimitive)
                result?.let { put("result", it) }
                error?.let { put("error", it) }
            }
            relay.inject(
                signerKey.sign(
                    UnsignedEvent(Kinds.NOSTR_CONNECT, Nip44.encrypt(response.toString(), key), listOf(listOf("p", event.pubkey))),
                ),
            )
        }
    }

    @Test
    fun bunkerConnectSignAndReject() = runBlocking {
        FakeRelay().use { relay ->
            val signerKey = KeyPair.generate()
            val userKey = KeyPair.generate()
            bunker(relay, signerKey, userKey, secret = "s3cr3t")
            val uri = BunkerUri.parse("bunker://${signerKey.publicKeyHex}?relay=${relay.url}&secret=s3cr3t")!!

            val session = Nip46Login(client).connectBunker(uri, "Unchain") {}
            assertEquals(userKey.publicKeyHex, session.userPubkey)

            val clientKey = KeyPair(session.clientKey)
            val transport = Nip46Transport(client, clientKey, session.remoteSignerPubkey, session.relays)
            val signer = Nip46Signer(transport, session.userPubkey, clientKey)
            val signed = signer.sign(UnsignedEvent(24242, "Upload Blob", listOf(listOf("t", "upload"))))
            assertTrue(signed.verify())
            assertEquals(userKey.publicKeyHex, signed.pubkey)

            bunker(relay, signerKey, userKey, secret = "s3cr3t", reject = true)
            val error = assertThrows(UnchainException::class.java) {
                runBlocking { signer.sign(UnsignedEvent(1, "no")) }
            }
            assertEquals(ErrorCode.SIGNATURE_REJECTED, error.code)
        }
    }

    @Test
    fun nostrConnectRequiresOurSecret() = runBlocking {
        FakeRelay().use { relay ->
            val signerKey = KeyPair.generate()
            val userKey = KeyPair.generate()
            bunker(relay, signerKey, userKey, secret = "")
            val offer = Nip46Login(client).Offer(listOf(relay.url), "Unchain", "https://example.com")
            val clientPubkey = offer.uri.removePrefix("nostrconnect://").substringBefore('?')
            val secret = offer.uri.substringAfter("secret=").substringBefore('&')
            val waiting = async(kotlinx.coroutines.Dispatchers.IO) { offer.await(10_000) }
            Thread.sleep(500)
            fun respond(key: KeyPair, result: String) {
                val conversation = Nip44.conversationKey(key.privateKey, clientPubkey.hexToBytes())
                val body = buildJsonObject { put("id", "x"); put("result", result) }.toString()
                relay.inject(key.sign(UnsignedEvent(Kinds.NOSTR_CONNECT, Nip44.encrypt(body, conversation), listOf(listOf("p", clientPubkey)))))
            }
            respond(KeyPair.generate(), "guessed-wrong")
            respond(signerKey, secret)
            val session = waiting.await()
            assertEquals(signerKey.publicKeyHex, session.remoteSignerPubkey)
            assertEquals(userKey.publicKeyHex, session.userPubkey)
        }
    }

    @Test
    fun bunkerUriParsing() {
        val key = "ab".repeat(32)
        val uri = BunkerUri.parse("bunker://$key?relay=wss%3A%2F%2Fr1.example&relay=wss://r2.example&secret=a%20b")!!
        assertEquals(listOf("wss://r1.example", "wss://r2.example"), uri.relays)
        assertEquals("a b", uri.secret)
        assertEquals(null, BunkerUri.parse("bunker://$key"))
        assertEquals(null, BunkerUri.parse("bunker://nothex?relay=wss://r"))
        assertEquals(null, BunkerUri.parse("https://example.com"))
    }

    @Test
    fun publicationTagsFollowTheSpecs() {
        val media = MediaAttachment(
            url = "https://cdn.example/${"c".repeat(64)}.mp4",
            fallbacks = listOf("https://b.example/x.mp4"),
            sha256 = "c".repeat(64),
            mime = "video/mp4",
            size = 1_000_000,
            width = 1080,
            height = 1920,
            durationSeconds = 10.0,
            thumbnailUrls = listOf("https://cdn.example/t.jpg"),
        )
        val provenance = Provenance("https://x.com/a/status/1", "Alice", "twitter", "1", license = "CC-BY")
        fun draft(type: PublicationType) = PublicationDraft(
            type, "text", "Title", media, provenance,
            hashtags = PublicationBuilder.hashtags("#Nostr, video  video"), contentWarning = "flash",
            attribution = "Source: Alice",
        )

        val note = PublicationBuilder.build(draft(PublicationType.NOTE))
        assertEquals("text\n\n${media.url}\n\nSource: Alice", note.content)
        val imeta = note.tags.first { it[0] == "imeta" }
        assertTrue("url ${media.url}" in imeta)
        assertTrue("x ${media.sha256}" in imeta)
        assertTrue("dim 1080x1920" in imeta)
        assertTrue("bitrate 800000" in imeta)
        assertTrue("fallback https://b.example/x.mp4" in imeta)
        assertTrue(listOf("t", "nostr") in note.tags && listOf("t", "video") in note.tags)
        assertEquals(1, note.tags.count { it == listOf("t", "video") })

        val short = PublicationBuilder.build(draft(PublicationType.SHORT_VIDEO))
        assertEquals(22, short.kind)
        assertTrue(listOf("title", "Title") in short.tags)
        assertTrue(listOf("origin", "twitter", "1", "https://x.com/a/status/1") in short.tags)
        assertTrue(listOf("content-warning", "flash") in short.tags)
        assertTrue(short.tags.none { it[0] == "d" })

        val addressable = PublicationBuilder.build(draft(PublicationType.ADDRESSABLE_VIDEO))
        assertEquals(34235, addressable.kind)
        assertTrue(addressable.tags.any { it[0] == "d" })

        val file = PublicationBuilder.build(draft(PublicationType.FILE_METADATA))
        assertEquals(1063, file.kind)
        assertTrue(listOf("x", media.sha256) in file.tags)
        assertTrue(listOf("size", "1000000") in file.tags)
    }
}
