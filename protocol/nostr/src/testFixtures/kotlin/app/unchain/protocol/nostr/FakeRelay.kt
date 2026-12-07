package app.unchain.protocol.nostr

import app.unchain.protocol.nostr.relay.Filter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.CopyOnWriteArrayList

/** A small but honest NIP-01 relay, with optional NIP-42 authentication. */
class FakeRelay(private val requireAuth: Boolean = false) : AutoCloseable {
    private class Subscription(val socket: WebSocket, val id: String, val filters: List<Filter>)

    private val server = MockWebServer()
    private val subscriptions = CopyOnWriteArrayList<Subscription>()
    private val authenticated = CopyOnWriteArrayList<WebSocket>()
    val stored = CopyOnWriteArrayList<NostrEvent>()

    /** Lets a test play the part of another client connected to the relay. */
    @Volatile
    var onEvent: ((NostrEvent) -> Unit)? = null

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().webSocketUpgrade(listener()).build()
        }
        server.start()
    }

    val url: String get() = server.url("/").toString().replace("http://", "ws://").trimEnd('/')

    fun inject(event: NostrEvent) {
        if (event.kind !in 20_000..29_999) stored.add(event)
        subscriptions.filter { sub -> sub.filters.any { it.matches(event) } }.forEach {
            it.socket.send("[\"EVENT\",\"${it.id}\",${event.toJson()}]")
        }
    }

    private fun listener() = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
            if (requireAuth) webSocket.send("[\"AUTH\",\"challenge-123\"]")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = Json.parseToJsonElement(text).jsonArray
            when (message[0].jsonPrimitive.content) {
                "REQ" -> request(webSocket, message)
                "EVENT" -> publish(webSocket, decode(message))
                "AUTH" -> {
                    val event = decode(message)
                    val ok = event.verify() && event.kind == Kinds.CLIENT_AUTH && event.tag("challenge") == "challenge-123"
                    if (ok) authenticated.add(webSocket)
                    webSocket.send("[\"OK\",\"${event.id}\",$ok,\"\"]")
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            subscriptions.removeIf { it.socket == webSocket }
            webSocket.close(1000, null)
        }
    }

    private fun decode(message: JsonArray) = NostrJson.decodeFromJsonElement(NostrEvent.serializer(), message[1])

    private fun request(socket: WebSocket, message: JsonArray) {
        val id = message[1].jsonPrimitive.content
        if (requireAuth && socket !in authenticated) {
            socket.send("[\"CLOSED\",\"$id\",\"auth-required: log in\"]")
            return
        }
        val filters = message.drop(2).map { parse(it.jsonObject) }
        subscriptions.add(Subscription(socket, id, filters))
        stored.filter { event -> filters.any { it.matches(event) } }.forEach {
            socket.send("[\"EVENT\",\"$id\",${it.toJson()}]")
        }
        socket.send("[\"EOSE\",\"$id\"]")
    }

    private fun publish(socket: WebSocket, event: NostrEvent) {
        if (requireAuth && socket !in authenticated) {
            socket.send("[\"OK\",\"${event.id}\",false,\"auth-required: log in\"]")
            return
        }
        if (!event.verify()) {
            socket.send("[\"OK\",\"${event.id}\",false,\"invalid: bad signature\"]")
            return
        }
        socket.send("[\"OK\",\"${event.id}\",true,\"\"]")
        inject(event)
        onEvent?.invoke(event)
    }

    private fun parse(json: JsonObject): Filter {
        fun strings(key: String) = json[key]?.jsonArray?.map { it.jsonPrimitive.content }
        return Filter(
            ids = strings("ids"),
            authors = strings("authors"),
            kinds = json["kinds"]?.jsonArray?.map { it.jsonPrimitive.int },
            tags = json.keys.filter { it.startsWith("#") }.associate { it.drop(1) to strings(it)!! },
            since = json["since"]?.jsonPrimitive?.long,
        )
    }

    override fun close() = server.close()
}
