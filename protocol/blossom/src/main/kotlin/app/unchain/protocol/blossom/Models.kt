package app.unchain.protocol.blossom

import app.unchain.core.common.UrlPolicy
import app.unchain.protocol.nostr.Kinds
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.UnsignedEvent
import app.unchain.protocol.nostr.nowSeconds
import kotlinx.serialization.Serializable
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/** BUD-02 blob descriptor. */
@Serializable
data class BlobDescriptor(
    val url: String,
    val sha256: String,
    val size: Long,
    val type: String? = null,
    val uploaded: Long? = null,
)

/** Something that can be read from the start any number of times without being held in memory. */
interface BlobSource {
    val length: Long
    fun open(): InputStream
}

class FileBlobSource(private val file: File) : BlobSource {
    override val length: Long get() = file.length()
    override fun open(): InputStream = file.inputStream()
}

/** What a server advertises through `OPTIONS` (BUD-01 feature discovery). */
data class ServerCapabilities(
    val answersOptions: Boolean,
    val pathUpload: Boolean,
    val legacyUpload: Boolean,
    val preflight: Boolean,
    val pathMirror: Boolean,
    val legacyMirror: Boolean,
    val delete: Boolean,
    val list: Boolean,
    val media: Boolean,
)

/** BUD-11 authorization tokens (kind 24242). They are sent over HTTP and never to relays. */
object BlossomAuth {
    enum class Verb(val tag: String) { GET("get"), UPLOAD("upload"), LIST("list"), DELETE("delete"), MEDIA("media") }

    const val MIN_LIFETIME_SECONDS = 600L
    private const val MAX_LIFETIME_SECONDS = 7_200L

    /** Long enough to finish sending [bytes] on a slow connection, never more than two hours. */
    fun lifetimeFor(bytes: Long): Long =
        (MIN_LIFETIME_SECONDS + bytes / (200 * 1024)).coerceAtMost(MAX_LIFETIME_SECONDS)

    /**
     * Least privilege: one verb, one server and, whenever the operation names a blob, that blob.
     */
    fun token(
        verb: Verb,
        server: String,
        sha256: String?,
        description: String,
        lifetimeSeconds: Long = MIN_LIFETIME_SECONDS,
        now: Long = nowSeconds(),
    ): UnsignedEvent {
        val host = requireNotNull(UrlPolicy.hostOf(server)) { "not a server URL" }
        return UnsignedEvent(
            kind = Kinds.BLOSSOM_AUTH,
            content = description,
            // Slightly in the past: BUD-11 rejects tokens "from the future" and clocks drift.
            createdAt = now - 30,
            tags = buildList {
                add(listOf("t", verb.tag))
                add(listOf("expiration", (now + lifetimeSeconds).toString()))
                sha256?.let { add(listOf("x", it)) }
                add(listOf("server", host))
            },
        )
    }

    /** BUD-11: base64url without padding. [legacy] is the pre-BUD-11 encoding some servers keep. */
    fun header(token: NostrEvent, legacy: Boolean = false): String {
        val bytes = token.toJson().toByteArray()
        val encoded = if (legacy) {
            Base64.getEncoder().encodeToString(bytes)
        } else {
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
        return "Nostr $encoded"
    }
}

/** BUD-10 `blossom:` URI. */
data class BlossomUri(
    val sha256: String,
    val extension: String,
    val servers: List<String> = emptyList(),
    val authors: List<String> = emptyList(),
    val size: Long? = null,
) {
    override fun toString(): String {
        val query = buildList {
            servers.forEach { add("xs=" + URLEncoder.encode(it, "UTF-8")) }
            authors.forEach { add("as=$it") }
            // Qualified: a bare `size` here would be the list's own size.
            this@BlossomUri.size?.let { add("sz=$it") }
        }.joinToString("&")
        return "blossom:$sha256.$extension" + if (query.isEmpty()) "" else "?$query"
    }

    companion object {
        private val PATTERN = Regex("^blossom:([0-9a-f]{64})(?:\\.([a-z0-9]{1,8}))?(?:\\?(.*))?$", RegexOption.IGNORE_CASE)
        private val HASH = Regex("(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])")

        fun parse(text: String): BlossomUri? {
            val match = PATTERN.matchEntire(text.trim()) ?: return null
            val params = match.groupValues[3].split('&').mapNotNull { part ->
                if ('=' !in part) return@mapNotNull null
                runCatching { part.substringBefore('=') to URLDecoder.decode(part.substringAfter('='), "UTF-8") }.getOrNull()
            }
            return BlossomUri(
                sha256 = match.groupValues[1].lowercase(),
                extension = match.groupValues[2].lowercase().ifEmpty { "bin" },
                servers = params.filter { it.first == "xs" }.mapNotNull { UrlPolicy.normalizeServer(it.second) }.distinct().take(10),
                authors = params.filter { it.first == "as" }.map { it.second.lowercase() }
                    .filter { it.length == 64 && it.all { c -> Character.digit(c, 16) >= 0 } }.take(5),
                size = params.firstOrNull { it.first == "sz" }?.second?.toLongOrNull()?.takeIf { it > 0 },
            )
        }

        /** BUD-03: the blob's hash is the last 64-hex run in the URL. */
        fun hashInUrl(url: String): String? =
            HASH.findAll(url.substringBefore('?').substringBefore('#')).lastOrNull()?.value?.lowercase()
    }
}

/** Free public Blossom servers verified to accept video uploads without payment or allowlisting. */
object DefaultBlossomServers {
    val FREE = listOf(
        "https://blossom.primal.net",
        "https://blossom.band",
        "https://nostr.download",
        "https://blossom.yakihonne.com",
    )
}

/** BUD-03 user server list (kind 10063). */
object UserServerList {
    fun parse(event: NostrEvent): List<String> =
        if (event.kind != Kinds.BLOSSOM_SERVERS) {
            emptyList()
        } else {
            event.tagValues("server").mapNotNull(UrlPolicy::normalizeServer).distinct().take(20)
        }

    /** Keeps whatever else the existing event carried, so other clients' tags survive an update. */
    fun build(servers: List<String>, previous: NostrEvent? = null): UnsignedEvent = UnsignedEvent(
        kind = Kinds.BLOSSOM_SERVERS,
        content = previous?.content.orEmpty(),
        tags = servers.map { listOf("server", it) } +
            previous?.tags.orEmpty().filter { it.firstOrNull() != "server" },
    )
}
