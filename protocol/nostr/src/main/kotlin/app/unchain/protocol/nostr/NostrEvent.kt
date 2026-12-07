package app.unchain.protocol.nostr

import app.unchain.core.common.hexToBytes
import app.unchain.core.common.isHex64
import app.unchain.core.common.sha256
import app.unchain.core.common.toHex
import app.unchain.protocol.nostr.crypto.Schnorr
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Shared parser: tolerant of unknown fields, strict about types. */
val NostrJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

@Serializable
data class NostrEvent(
    val id: String,
    val pubkey: String,
    @SerialName("created_at") val createdAt: Long,
    val kind: Int,
    val tags: List<List<String>>,
    val content: String,
    val sig: String,
) {
    fun tag(name: String): String? = tags.firstOrNull { it.size >= 2 && it[0] == name }?.get(1)

    fun tagValues(name: String): List<String> = tags.filter { it.size >= 2 && it[0] == name }.map { it[1] }

    /** Recomputes the id and checks the signature. Relays and signers are never trusted. */
    fun verify(): Boolean =
        pubkey.isHex64() && id.isHex64() && sig.length == 128 &&
            id == EventId.compute(pubkey, createdAt, kind, tags, content) &&
            Schnorr.verify(id, pubkey, sig)

    fun toJson(): String = NostrJson.encodeToString(serializer(), this)

    companion object {
        fun fromJson(json: String): NostrEvent? =
            runCatching { NostrJson.decodeFromString(serializer(), json) }.getOrNull()
    }
}

/** An event before a signer fills in `id`, `pubkey` and `sig`. */
@Serializable
data class UnsignedEvent(
    val kind: Int,
    val content: String,
    val tags: List<List<String>> = emptyList(),
    @SerialName("created_at") val createdAt: Long = nowSeconds(),
)

fun nowSeconds(): Long = System.currentTimeMillis() / 1000

/**
 * NIP-01 ids: SHA-256 over `[0,pubkey,created_at,kind,tags,content]`, serialised with exactly
 * the escapes the spec lists. A general-purpose JSON encoder may escape more and change the hash.
 */
object EventId {
    fun compute(pubkey: String, event: UnsignedEvent): String =
        compute(pubkey, event.createdAt, event.kind, event.tags, event.content)

    fun compute(pubkey: String, createdAt: Long, kind: Int, tags: List<List<String>>, content: String): String =
        sha256(canonical(pubkey, createdAt, kind, tags, content).encodeToByteArray()).toHex()

    fun canonical(pubkey: String, createdAt: Long, kind: Int, tags: List<List<String>>, content: String): String =
        buildString {
            append("[0,\"").append(pubkey).append("\",").append(createdAt).append(',').append(kind).append(",[")
            tags.forEachIndexed { tagIndex, tag ->
                if (tagIndex > 0) append(',')
                append('[')
                tag.forEachIndexed { valueIndex, value ->
                    if (valueIndex > 0) append(',')
                    appendEscaped(value)
                }
                append(']')
            }
            append("],")
            appendEscaped(content)
            append(']')
        }

    private fun StringBuilder.appendEscaped(value: String) {
        append('"')
        for (char in value) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> append(char)
            }
        }
        append('"')
    }
}

/** Checks that a signer answered with the event we asked for, signed by the expected key. */
fun NostrEvent.matches(request: UnsignedEvent, expectedPubkey: String): Boolean =
    pubkey == expectedPubkey && kind == request.kind && createdAt == request.createdAt &&
        content == request.content && tags == request.tags

internal fun String.hex(): ByteArray = hexToBytes()

object Kinds {
    const val METADATA = 0
    const val TEXT_NOTE = 1
    const val FILE_METADATA = 1063
    const val VIDEO = 21
    const val SHORT_VIDEO = 22
    const val ADDRESSABLE_VIDEO = 34235
    const val ADDRESSABLE_SHORT_VIDEO = 34236
    const val RELAY_LIST = 10002
    const val BLOSSOM_SERVERS = 10063
    const val CLIENT_AUTH = 22242
    const val NOSTR_CONNECT = 24133
    const val BLOSSOM_AUTH = 24242
    const val HTTP_AUTH = 27235
}
