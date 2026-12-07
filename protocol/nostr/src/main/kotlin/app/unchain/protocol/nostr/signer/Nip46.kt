package app.unchain.protocol.nostr.signer

// NIP-46 remote signing, adapted from Athena (github.com/Lwb89dev/athena), same author.

import app.unchain.core.common.AppLog
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.UrlPolicy
import app.unchain.core.common.hexToBytes
import app.unchain.core.common.isHex64
import app.unchain.core.common.toHex
import app.unchain.protocol.nostr.Kinds
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.NostrJson
import app.unchain.protocol.nostr.UnsignedEvent
import app.unchain.protocol.nostr.crypto.KeyPair
import app.unchain.protocol.nostr.crypto.Nip44
import app.unchain.protocol.nostr.crypto.randomBytes
import app.unchain.protocol.nostr.matches
import app.unchain.protocol.nostr.nowSeconds
import app.unchain.protocol.nostr.relay.Filter
import app.unchain.protocol.nostr.relay.NostrRelayClient
import app.unchain.protocol.nostr.relay.RelayMessage
import app.unchain.protocol.nostr.relay.RelaySocket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

private fun parseQuery(query: String): List<Pair<String, String>> =
    query.split('&').filter { it.isNotBlank() }.mapNotNull { part ->
        runCatching {
            part.substringBefore('=') to URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
        }.getOrNull()
    }

/** `bunker://<remote-signer-pubkey>?relay=wss://…&secret=…` */
data class BunkerUri(val remoteSignerPubkey: String, val relays: List<String>, val secret: String?) {
    companion object {
        private const val SCHEME = "bunker://"

        fun parse(value: String): BunkerUri? {
            val text = value.trim()
            if (!text.startsWith(SCHEME, ignoreCase = true)) return null
            val body = text.substring(SCHEME.length)
            val pubkey = body.substringBefore('?').trimEnd('/').lowercase()
            if (!pubkey.isHex64()) return null
            val params = parseQuery(body.substringAfter('?', ""))
            val relays = params.filter { it.first == "relay" }.mapNotNull { UrlPolicy.normalizeRelay(it.second) }.distinct()
            if (relays.isEmpty()) return null
            return BunkerUri(pubkey, relays.take(8), params.firstOrNull { it.first == "secret" }?.second?.ifBlank { null })
        }
    }
}

/** Permissions Unchain needs: publishing kinds, Blossom authorization, relay auth. */
object Nip46Permissions {
    val KINDS = listOf(
        Kinds.TEXT_NOTE, Kinds.VIDEO, Kinds.SHORT_VIDEO, Kinds.FILE_METADATA, Kinds.ADDRESSABLE_VIDEO,
        Kinds.ADDRESSABLE_SHORT_VIDEO, Kinds.RELAY_LIST, Kinds.BLOSSOM_SERVERS, Kinds.CLIENT_AUTH, Kinds.BLOSSOM_AUTH,
    )

    val REQUESTED: String = KINDS.joinToString(",") { "sign_event:$it" }
}

/** What the client stores to talk to the bunker again later. */
data class Nip46Session(
    val clientKey: ByteArray,
    val remoteSignerPubkey: String,
    val relays: List<String>,
    val userPubkey: String,
)

/**
 * The transport: NIP-44 encrypted JSON-RPC in kind 24133 events. Relays are connected per call,
 * which makes reconnection after network changes or process death automatic.
 */
class Nip46Transport(
    private val relayClient: NostrRelayClient,
    private val clientKey: KeyPair,
    private val remoteSignerPubkey: String,
    var relays: List<String>,
    private val onAuthUrl: (String) -> Unit = {},
    private val timeoutMillis: Long = 90_000,
) {
    private val conversationKey = Nip44.conversationKey(clientKey.privateKey, remoteSignerPubkey.hexToBytes())
    private val lock = Mutex()

    suspend fun call(method: String, params: List<String>): String = lock.withLock {
        val requestId = randomBytes(8).toHex()
        val request = buildJsonObject {
            put("id", requestId)
            put("method", method)
            putJsonArray("params") { params.forEach { add(it) } }
        }.toString()
        val envelope = clientKey.sign(
            UnsignedEvent(
                kind = Kinds.NOSTR_CONNECT,
                content = Nip44.encrypt(request, conversationKey),
                tags = listOf(listOf("p", remoteSignerPubkey)),
            ),
        )
        val filter = Filter(
            authors = listOf(remoteSignerPubkey),
            kinds = listOf(Kinds.NOSTR_CONNECT),
            tags = mapOf("p" to listOf(clientKey.publicKeyHex)),
            // Slack for a signer whose clock differs from ours.
            since = nowSeconds() - 120,
        )
        val answer = CompletableDeferred<Result<String>>()
        val failures = AtomicInteger()
        val sockets = relays.map { relayClient.open(it) }
        try {
            withTimeoutOrNull(timeoutMillis) {
                coroutineScope {
                    val readers = sockets.map { socket ->
                        launch { exchange(socket, filter, envelope, requestId, answer, failures, sockets.size) }
                    }
                    answer.await()
                    readers.forEach { it.cancel() }
                }
            } ?: throw UnchainException(ErrorCode.SIGNATURE_TIMEOUT, "the bunker did not answer $method")
        } finally {
            sockets.forEach(RelaySocket::close)
        }
        answer.await().getOrThrow()
    }

    private suspend fun exchange(
        socket: RelaySocket,
        filter: Filter,
        envelope: NostrEvent,
        requestId: String,
        answer: CompletableDeferred<Result<String>>,
        failures: AtomicInteger,
        total: Int,
    ) {
        fun relayFailed() {
            if (failures.incrementAndGet() == total) {
                answer.complete(Result.failure(UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "no bunker relay is reachable")))
            }
        }
        if (!socket.awaitOpen()) return relayFailed()
        val subscription = randomBytes(8).toHex()
        socket.subscribe(subscription, listOf(filter))
        // Kind 24133 is ephemeral: publish only once the subscription is live. A relay that never
        // sends EOSE still gets the request after a short wait.
        if (withTimeoutOrNull(3_000) { awaitSubscription(socket) } == false) return relayFailed()
        socket.sendEvent(envelope)
        while (!answer.isCompleted) {
            when (val message = socket.receive()) {
                is RelayMessage.Event -> handle(message.event, requestId, answer)
                is RelayMessage.Disconnected -> return relayFailed()
                else -> Unit
            }
        }
    }

    private suspend fun awaitSubscription(socket: RelaySocket): Boolean {
        while (true) {
            when (socket.receive()) {
                is RelayMessage.Eose -> return true
                is RelayMessage.Disconnected -> return false
                else -> Unit
            }
        }
    }

    private fun handle(event: NostrEvent, requestId: String, answer: CompletableDeferred<Result<String>>) {
        if (event.kind != Kinds.NOSTR_CONNECT || event.pubkey != remoteSignerPubkey || !event.verify()) return
        val body = decryptBody(event.content, conversationKey) ?: return
        if (body.string("id") != requestId) return
        val result = body.string("result")
        val error = body.string("error")
        when {
            // Not a failure: the bunker wants the user to approve in a browser, then answers again.
            result == "auth_url" -> error?.takeIf { it.startsWith("https://") }?.let(onAuthUrl)
            !error.isNullOrBlank() -> {
                val rejected = listOf("reject", "denied", "no permission", "not authorized", "unauthorized")
                    .any { error.contains(it, ignoreCase = true) }
                val code = if (rejected) ErrorCode.SIGNATURE_REJECTED else ErrorCode.SIGNER_UNAVAILABLE
                answer.complete(Result.failure(UnchainException(code, "bunker: $error")))
            }
            result != null -> answer.complete(Result.success(result))
            else -> answer.complete(Result.failure(UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "empty bunker response")))
        }
    }
}

private fun decryptBody(content: String, conversationKey: ByteArray): JsonObject? = runCatching {
    NostrJson.parseToJsonElement(Nip44.decrypt(content, conversationKey)) as? JsonObject
}.onFailure { AppLog.d("Nip46", "undecryptable 24133 event") }.getOrNull()

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

class Nip46Signer(private val transport: Nip46Transport, override val pubkey: String, private val clientKey: KeyPair) : NostrSigner {

    override suspend fun sign(event: UnsignedEvent): NostrEvent {
        val template = buildJsonObject {
            put("pubkey", pubkey)
            put("created_at", event.createdAt)
            put("kind", event.kind)
            putJsonArray("tags") { event.tags.forEach { tag -> add(kotlinx.serialization.json.JsonArray(tag.map(::JsonPrimitive))) } }
            put("content", event.content)
        }.toString()
        val result = transport.call("sign_event", listOf(template))
        val signed = NostrEvent.fromJson(result)
            ?: throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "bunker returned an unusable sign_event result")
        if (!signed.matches(event, pubkey) || !signed.verify()) {
            throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "bunker returned an event that does not match the request")
        }
        return signed
    }

    override suspend fun nip44Encrypt(plaintext: String, peer: String): String =
        transport.call("nip44_encrypt", listOf(peer, plaintext))

    override suspend fun nip44Decrypt(ciphertext: String, peer: String): String =
        transport.call("nip44_decrypt", listOf(peer, ciphertext))

    /** Courtesy notice on logout; the client key is discarded regardless. */
    suspend fun logout() {
        runCatching { withTimeoutOrNull(8_000) { transport.call("logout", emptyList()) } }
    }

    override fun close() = clientKey.destroy()
}

/** The two ways of pairing with a remote signer. */
class Nip46Login(private val relayClient: NostrRelayClient) {

    /** Flow started from a `bunker://` string pasted or scanned by the user. */
    suspend fun connectBunker(bunker: BunkerUri, appName: String, onAuthUrl: (String) -> Unit): Nip46Session {
        val clientKey = KeyPair.generate()
        val transport = Nip46Transport(relayClient, clientKey, bunker.remoteSignerPubkey, bunker.relays, onAuthUrl)
        val metadata = buildJsonObject { put("name", appName) }.toString()
        transport.call("connect", listOf(bunker.remoteSignerPubkey, bunker.secret.orEmpty(), Nip46Permissions.REQUESTED, metadata))
        return finish(transport, clientKey, bunker.remoteSignerPubkey)
    }

    /** Flow where we show a `nostrconnect://` string and wait for the signer to call us. */
    inner class Offer(val relays: List<String>, appName: String, url: String) {
        private val clientKey = KeyPair.generate()
        private val secret = randomBytes(16).toHex()

        val uri: String = buildString {
            fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
            append("nostrconnect://").append(clientKey.publicKeyHex).append('?')
            relays.forEach { append("relay=").append(encode(it)).append('&') }
            append("secret=").append(secret)
            append("&perms=").append(encode(Nip46Permissions.REQUESTED))
            append("&name=").append(encode(appName))
            append("&url=").append(encode(url))
        }

        suspend fun await(timeoutMillis: Long = 180_000): Nip46Session {
            val remote = CompletableDeferred<String>()
            val sockets = relays.map { relayClient.open(it) }
            try {
                withTimeoutOrNull(timeoutMillis) {
                    coroutineScope {
                        val readers = sockets.map { socket -> launch { listen(socket, remote) } }
                        remote.await()
                        readers.forEach { it.cancel() }
                    }
                } ?: throw UnchainException(ErrorCode.SIGNATURE_TIMEOUT, "no signer connected in time")
            } finally {
                sockets.forEach(RelaySocket::close)
            }
            val remotePubkey = remote.await()
            return finish(Nip46Transport(relayClient, clientKey, remotePubkey, relays), clientKey, remotePubkey)
        }

        private suspend fun listen(socket: RelaySocket, remote: CompletableDeferred<String>) {
            if (!socket.awaitOpen()) return
            socket.subscribe(
                randomBytes(8).toHex(),
                listOf(
                    Filter(
                        kinds = listOf(Kinds.NOSTR_CONNECT),
                        tags = mapOf("p" to listOf(clientKey.publicKeyHex)),
                        since = nowSeconds() - 120,
                    ),
                ),
            )
            while (!remote.isCompleted) {
                when (val message = socket.receive()) {
                    is RelayMessage.Event -> {
                        val event = message.event
                        if (event.kind != Kinds.NOSTR_CONNECT || !event.verify()) continue
                        val key = Nip44.conversationKey(clientKey.privateKey, event.pubkey.hexToBytes())
                        val body = decryptBody(event.content, key) ?: continue
                        // The secret proves the sender actually saw our offer.
                        if (body.string("result") == secret) remote.complete(event.pubkey)
                    }
                    is RelayMessage.Disconnected -> return
                    else -> Unit
                }
            }
        }
    }

    private suspend fun finish(transport: Nip46Transport, clientKey: KeyPair, remotePubkey: String): Nip46Session {
        // The signer may move the session to relays of its choosing.
        runCatching {
            val updated = NostrJson.parseToJsonElement(transport.call("switch_relays", emptyList()))
            val relays = (updated as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { UrlPolicy.normalizeRelay((it as JsonPrimitive).content) }
            if (!relays.isNullOrEmpty()) transport.relays = relays
        }.onFailure { AppLog.d("Nip46", "switch_relays not supported") }
        val userPubkey = transport.call("get_public_key", emptyList()).lowercase()
        if (!userPubkey.isHex64()) throw UnchainException(ErrorCode.SIGNER_UNAVAILABLE, "bunker returned a malformed public key")
        return Nip46Session(clientKey.privateKey.copyOf(), remotePubkey, transport.relays, userPubkey)
    }
}
