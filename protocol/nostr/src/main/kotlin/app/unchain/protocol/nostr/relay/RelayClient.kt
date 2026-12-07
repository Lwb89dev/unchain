package app.unchain.protocol.nostr.relay

import app.unchain.core.common.AppLog
import app.unchain.protocol.nostr.Kinds
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.NostrJson
import app.unchain.protocol.nostr.UnsignedEvent
import app.unchain.protocol.nostr.crypto.randomBytes
import app.unchain.core.common.toHex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

data class Filter(
    val ids: List<String>? = null,
    val authors: List<String>? = null,
    val kinds: List<Int>? = null,
    val tags: Map<String, List<String>> = emptyMap(),
    val since: Long? = null,
    val until: Long? = null,
    val limit: Int? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        ids?.let { list -> putJsonArray("ids") { list.forEach { add(it) } } }
        authors?.let { list -> putJsonArray("authors") { list.forEach { add(it) } } }
        kinds?.let { list -> putJsonArray("kinds") { list.forEach { add(it) } } }
        tags.forEach { (name, values) -> putJsonArray("#$name") { values.forEach { add(it) } } }
        since?.let { put("since", it) }
        until?.let { put("until", it) }
        limit?.let { put("limit", it) }
    }

    /** Relays may send anything; only events that actually match are accepted. */
    fun matches(event: NostrEvent): Boolean =
        (ids == null || event.id in ids) &&
            (authors == null || event.pubkey in authors) &&
            (kinds == null || event.kind in kinds) &&
            (since == null || event.createdAt >= since) &&
            (until == null || event.createdAt <= until) &&
            tags.all { (name, values) -> event.tags.any { it.size >= 2 && it[0] == name && it[1] in values } }
}

sealed interface RelayMessage {
    data class Event(val subscriptionId: String, val event: NostrEvent) : RelayMessage
    data class Ok(val eventId: String, val accepted: Boolean, val message: String) : RelayMessage
    data class Eose(val subscriptionId: String) : RelayMessage
    data class Closed(val subscriptionId: String, val message: String) : RelayMessage
    data class Notice(val message: String) : RelayMessage
    data class Auth(val challenge: String) : RelayMessage
    data class Disconnected(val reason: String) : RelayMessage

    companion object {
        fun parse(text: String): RelayMessage? = runCatching {
            val array = NostrJson.parseToJsonElement(text) as JsonArray
            fun string(index: Int): String = (array.getOrNull(index) as? JsonPrimitive)?.contentOrNull.orEmpty()
            when (string(0)) {
                "EVENT" -> Event(string(1), NostrJson.decodeFromJsonElement(NostrEvent.serializer(), array[2]))
                "OK" -> Ok(string(1), (array[2] as JsonPrimitive).booleanOrNull == true, string(3))
                "EOSE" -> Eose(string(1))
                "CLOSED" -> Closed(string(1), string(2))
                "NOTICE" -> Notice(string(1))
                "AUTH" -> Auth(string(1))
                else -> null
            }
        }.getOrNull()
    }
}

data class RelayAck(val relay: String, val accepted: Boolean, val message: String)

/** Signs a NIP-42 authentication event, or returns null to stay anonymous. */
fun interface RelayAuthenticator {
    suspend fun sign(event: UnsignedEvent): NostrEvent?
}

/** One websocket to one relay. Short-lived: opened for an operation and closed after it. */
class RelaySocket(val url: String, client: OkHttpClient) : AutoCloseable {
    private val incoming = Channel<RelayMessage>(capacity = 512)
    private val opened = CompletableDeferred<Boolean>()
    private var challenge: String? = null

    private val socket: WebSocket = client.newWebSocket(
        Request.Builder().url(url).build(),
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.complete(true)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > MAX_FRAME) return
                val message = RelayMessage.parse(text) ?: return
                if (message is RelayMessage.Auth) challenge = message.challenge
                // Dropping under pressure is preferable to blocking the reader thread.
                incoming.trySend(message)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                finish("closed $code $reason")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                finish(t.message ?: t.javaClass.simpleName)
            }
        },
    )

    private fun finish(reason: String) {
        opened.complete(false)
        incoming.trySend(RelayMessage.Disconnected(reason))
        incoming.close()
    }

    suspend fun awaitOpen(timeoutMillis: Long = 10_000): Boolean =
        withTimeoutOrNull(timeoutMillis) { opened.await() } == true

    suspend fun receive(): RelayMessage =
        incoming.receiveCatching().getOrNull() ?: RelayMessage.Disconnected("closed")

    fun sendEvent(event: NostrEvent, verb: String = "EVENT") {
        socket.send(
            buildJsonArray {
                add(verb)
                add(NostrJson.encodeToJsonElement(NostrEvent.serializer(), event))
            }.toString(),
        )
    }

    fun subscribe(subscriptionId: String, filters: List<Filter>) {
        socket.send(
            buildJsonArray {
                add("REQ")
                add(subscriptionId)
                filters.forEach { add(it.toJson()) }
            }.toString(),
        )
    }

    /** Answers the relay's NIP-42 challenge. True when the relay accepted it. */
    suspend fun authenticate(authenticator: RelayAuthenticator): Boolean {
        val current = challenge ?: return false
        val event = authenticator.sign(
            UnsignedEvent(
                kind = Kinds.CLIENT_AUTH,
                content = "",
                tags = listOf(listOf("relay", url), listOf("challenge", current)),
            ),
        ) ?: return false
        sendEvent(event, verb = "AUTH")
        return withTimeoutOrNull(15_000) {
            var result: Boolean? = null
            while (result == null) {
                when (val message = receive()) {
                    is RelayMessage.Ok -> if (message.eventId == event.id) result = message.accepted
                    is RelayMessage.Disconnected -> result = false
                    else -> Unit
                }
            }
            result
        } == true
    }

    override fun close() {
        socket.close(1000, null)
        incoming.close()
    }

    private companion object {
        const val MAX_FRAME = 512 * 1024
    }
}

interface NostrRelayClient {
    suspend fun publish(event: NostrEvent, relays: Collection<String>, auth: RelayAuthenticator? = null): List<RelayAck>

    /** One-shot query across relays; results are verified, deduplicated and newest first. */
    suspend fun query(
        filters: List<Filter>,
        relays: Collection<String>,
        timeoutMillis: Long = 8_000,
        auth: RelayAuthenticator? = null,
    ): List<NostrEvent>

    fun open(relay: String): RelaySocket
}

class OkHttpRelayClient(private val client: () -> OkHttpClient) : NostrRelayClient {

    override fun open(relay: String): RelaySocket = RelaySocket(relay, client())

    override suspend fun publish(
        event: NostrEvent,
        relays: Collection<String>,
        auth: RelayAuthenticator?,
    ): List<RelayAck> = coroutineScope {
        relays.distinct().map { relay -> async { publishOne(event, relay, auth) } }.awaitAll()
    }

    private suspend fun publishOne(event: NostrEvent, relay: String, auth: RelayAuthenticator?): RelayAck {
        val socket = runCatching { open(relay) }.getOrElse { return RelayAck(relay, false, "invalid relay URL") }
        return socket.use {
            if (!socket.awaitOpen()) return@use RelayAck(relay, false, "could not connect")
            socket.sendEvent(event)
            withTimeoutOrNull(20_000) {
                var authenticated = false
                var ack: RelayAck? = null
                while (ack == null) {
                    when (val message = socket.receive()) {
                        is RelayMessage.Ok -> if (message.eventId == event.id) {
                            if (!message.accepted && !authenticated && auth != null &&
                                message.message.startsWith("auth-required")
                            ) {
                                authenticated = true
                                if (socket.authenticate(auth)) {
                                    socket.sendEvent(event)
                                } else {
                                    ack = RelayAck(relay, false, message.message)
                                }
                            } else {
                                ack = RelayAck(relay, message.accepted, message.message.take(200))
                            }
                        }
                        is RelayMessage.Disconnected -> ack = RelayAck(relay, false, message.reason.take(200))
                        else -> Unit
                    }
                }
                ack
            } ?: RelayAck(relay, false, "no answer in time")
        }
    }

    override suspend fun query(
        filters: List<Filter>,
        relays: Collection<String>,
        timeoutMillis: Long,
        auth: RelayAuthenticator?,
    ): List<NostrEvent> = coroutineScope {
        val results = relays.distinct().map { relay -> async { queryOne(filters, relay, timeoutMillis, auth) } }.awaitAll()
        results.flatten()
            .distinctBy { it.id }
            .sortedByDescending { it.createdAt }
    }

    private suspend fun queryOne(
        filters: List<Filter>,
        relay: String,
        timeoutMillis: Long,
        auth: RelayAuthenticator?,
    ): List<NostrEvent> {
        val socket = runCatching { open(relay) }.getOrNull() ?: return emptyList()
        val events = mutableListOf<NostrEvent>()
        socket.use {
            withTimeoutOrNull(timeoutMillis) {
                if (!socket.awaitOpen(timeoutMillis)) return@withTimeoutOrNull
                var subscription = randomBytes(8).toHex()
                var authenticated = false
                socket.subscribe(subscription, filters)
                var done = false
                while (!done) {
                    when (val message = socket.receive()) {
                        is RelayMessage.Event -> if (message.subscriptionId == subscription &&
                            filters.any { it.matches(message.event) } && message.event.verify()
                        ) {
                            events.add(message.event)
                            if (events.size >= MAX_EVENTS) done = true
                        }
                        is RelayMessage.Eose -> if (message.subscriptionId == subscription) done = true
                        is RelayMessage.Closed -> if (message.subscriptionId == subscription) {
                            if (!authenticated && auth != null && message.message.startsWith("auth-required") &&
                                socket.authenticate(auth)
                            ) {
                                authenticated = true
                                subscription = randomBytes(8).toHex()
                                socket.subscribe(subscription, filters)
                            } else {
                                done = true
                            }
                        }
                        is RelayMessage.Disconnected -> {
                            AppLog.d("Relay", "$relay disconnected: ${message.reason}")
                            done = true
                        }
                        else -> Unit
                    }
                }
            }
        }
        return events
    }

    private companion object {
        const val MAX_EVENTS = 500
    }
}
