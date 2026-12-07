package app.unchain.protocol.nostr

import app.unchain.core.common.UrlPolicy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Kind 0, reduced to what the app displays. Every field is untrusted text. */
data class Profile(val name: String?, val displayName: String?, val picture: String?, val nip05: String?) {
    val label: String? get() = displayName?.takeIf { it.isNotBlank() } ?: name?.takeIf { it.isNotBlank() }

    companion object {
        fun parse(event: NostrEvent): Profile? {
            if (event.kind != Kinds.METADATA || event.content.length > 64_000) return null
            val json = runCatching { NostrJson.parseToJsonElement(event.content) as JsonObject }.getOrNull() ?: return null
            fun text(key: String, max: Int = 100) =
                (json[key] as? JsonPrimitive)?.contentOrNull?.trim()?.take(max)?.takeIf { it.isNotEmpty() }
            return Profile(
                name = text("name"),
                displayName = text("display_name") ?: text("displayName"),
                picture = text("picture", 2_000)?.takeIf { it.startsWith("https://") },
                nip05 = text("nip05", 200),
            )
        }
    }
}

object Nip05 {
    private val NAME = Regex("^[a-z0-9._-]+$")

    /** True only when the domain itself vouches for [pubkey]. Redirects are not followed. */
    fun verify(client: OkHttpClient, identifier: String, pubkey: String): Boolean {
        val name = identifier.substringBefore('@', "_").lowercase().ifEmpty { "_" }
        val domain = identifier.substringAfter('@').lowercase()
        if (!NAME.matches(name) || domain.isEmpty() || domain.any { it == '/' || it == '?' || it == '#' || it == '@' }) return false
        if (UrlPolicy.isLocalHost(domain.substringBefore(':'))) return false
        val url = runCatching {
            HttpUrl.Builder().scheme("https").host(domain).addPathSegments(".well-known/nostr.json")
                .addQueryParameter("name", name).build()
        }.getOrNull() ?: return false
        return runCatching {
            client.newBuilder().followRedirects(false).build()
                .newCall(Request.Builder().url(url).build()).execute().use { response ->
                    if (!response.isSuccessful) return false
                    val body = response.peekBody(1_000_000).string()
                    val names = (NostrJson.parseToJsonElement(body) as JsonObject)["names"] as JsonObject
                    (names[name] as? JsonPrimitive)?.contentOrNull == pubkey
                }
        }.getOrDefault(false)
    }
}

/** NIP-65 relay list entry. */
data class RelayEntry(val url: String, val read: Boolean = true, val write: Boolean = true)

object Nip65 {
    fun parse(event: NostrEvent): List<RelayEntry> {
        if (event.kind != Kinds.RELAY_LIST) return emptyList()
        return event.tags.filter { it.size >= 2 && it[0] == "r" }.mapNotNull { tag ->
            val url = UrlPolicy.normalizeRelay(tag[1]) ?: return@mapNotNull null
            val marker = tag.getOrNull(2)
            RelayEntry(url, read = marker != "write", write = marker != "read")
        }.distinctBy { it.url }.take(30)
    }

    fun build(relays: List<RelayEntry>): UnsignedEvent = UnsignedEvent(
        kind = Kinds.RELAY_LIST,
        content = "",
        tags = relays.filter { it.read || it.write }.map { relay ->
            when {
                relay.read && relay.write -> listOf("r", relay.url)
                relay.read -> listOf("r", relay.url, "read")
                else -> listOf("r", relay.url, "write")
            }
        },
    )
}

/** Where to look for a new user's profile and lists before we know their relays. */
object DefaultRelays {
    val BOOTSTRAP = listOf("wss://relay.damus.io", "wss://nos.lol", "wss://relay.primal.net", "wss://purplepag.es")
    val PUBLISH = listOf("wss://relay.damus.io", "wss://nos.lol", "wss://relay.primal.net")
    val NOSTR_CONNECT = listOf("wss://relay.nsec.app", "wss://relay.damus.io")
}
