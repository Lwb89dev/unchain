package app.unchain.protocol.nostr

import app.unchain.protocol.nostr.crypto.randomBytes
import app.unchain.core.common.toHex
import java.util.Locale

enum class PublicationType(val kind: Int) {
    NOTE(Kinds.TEXT_NOTE),
    VIDEO(Kinds.VIDEO),
    SHORT_VIDEO(Kinds.SHORT_VIDEO),
    ADDRESSABLE_VIDEO(Kinds.ADDRESSABLE_VIDEO),
    ADDRESSABLE_SHORT_VIDEO(Kinds.ADDRESSABLE_SHORT_VIDEO),
    FILE_METADATA(Kinds.FILE_METADATA),
}

/** The uploaded file, as it exists on the Blossom servers. */
data class MediaAttachment(
    val url: String,
    val fallbacks: List<String> = emptyList(),
    val sha256: String,
    val mime: String,
    val size: Long,
    val width: Int? = null,
    val height: Int? = null,
    val durationSeconds: Double? = null,
    val thumbnailUrls: List<String> = emptyList(),
    val blurhash: String? = null,
)

/** Where the content came from. Kept so a repost is never mistaken for the author's own work. */
data class Provenance(
    val originalUrl: String? = null,
    val originalAuthor: String? = null,
    val platform: String? = null,
    val originalId: String? = null,
    val acquiredAt: Long? = null,
    val license: String? = null,
)

data class PublicationDraft(
    val type: PublicationType,
    val text: String,
    val title: String,
    val media: MediaAttachment,
    val provenance: Provenance = Provenance(),
    val hashtags: List<String> = emptyList(),
    val contentWarning: String? = null,
    /** Human readable credit added to the content; null when the user removed it. */
    val attribution: String? = null,
    val publishedAt: Long? = null,
    /** `d` tag for the addressable kinds. */
    val identifier: String? = null,
)

object PublicationBuilder {

    fun hashtags(input: String): List<String> =
        input.split(Regex("[\\s,#]+"))
            .map { tag -> tag.filter { it.isLetterOrDigit() || it == '_' }.lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(30)

    fun build(draft: PublicationDraft, createdAt: Long = nowSeconds()): UnsignedEvent = when (draft.type) {
        PublicationType.NOTE -> note(draft, createdAt)
        PublicationType.FILE_METADATA -> fileMetadata(draft, createdAt)
        else -> video(draft, createdAt)
    }

    private fun content(draft: PublicationDraft, vararg extra: String): String =
        (listOf(draft.text.trim()) + extra + listOfNotNull(draft.attribution?.trim()))
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")

    private fun common(draft: PublicationDraft): List<List<String>> = buildList {
        draft.hashtags.forEach { add(listOf("t", it)) }
        draft.contentWarning?.let { add(listOf("content-warning", it)) }
        draft.provenance.originalUrl?.let { add(listOf("r", it)) }
        draft.provenance.license?.takeIf { it.isNotBlank() }?.let { add(listOf("license", it)) }
    }

    private fun note(draft: PublicationDraft, createdAt: Long): UnsignedEvent = UnsignedEvent(
        kind = Kinds.TEXT_NOTE,
        createdAt = createdAt,
        content = content(draft, draft.media.url),
        tags = listOf(imeta(draft)) + common(draft),
    )

    private fun video(draft: PublicationDraft, createdAt: Long): UnsignedEvent {
        val addressable = draft.type == PublicationType.ADDRESSABLE_VIDEO ||
            draft.type == PublicationType.ADDRESSABLE_SHORT_VIDEO
        val tags = buildList {
            if (addressable) add(listOf("d", draft.identifier ?: randomBytes(12).toHex()))
            add(listOf("title", draft.title))
            add(listOf("published_at", (draft.publishedAt ?: createdAt).toString()))
            add(listOf("alt", draft.title))
            add(imeta(draft))
            draft.media.durationSeconds?.let { add(listOf("duration", seconds(it))) }
            val provenance = draft.provenance
            if (provenance.platform != null && provenance.originalId != null && provenance.originalUrl != null) {
                add(listOf("origin", provenance.platform, provenance.originalId, provenance.originalUrl))
            }
            addAll(common(draft))
        }
        return UnsignedEvent(kind = draft.type.kind, createdAt = createdAt, content = content(draft), tags = tags)
    }

    private fun fileMetadata(draft: PublicationDraft, createdAt: Long): UnsignedEvent {
        val media = draft.media
        val tags = buildList {
            add(listOf("url", media.url))
            add(listOf("m", media.mime))
            add(listOf("x", media.sha256))
            add(listOf("ox", media.sha256))
            add(listOf("size", media.size.toString()))
            dimension(media)?.let { add(listOf("dim", it)) }
            media.blurhash?.let { add(listOf("blurhash", it)) }
            media.thumbnailUrls.firstOrNull()?.let {
                add(listOf("thumb", it))
                add(listOf("image", it))
            }
            if (draft.title.isNotBlank()) {
                add(listOf("summary", draft.title))
                add(listOf("alt", draft.title))
            }
            media.fallbacks.forEach { add(listOf("fallback", it)) }
            addAll(common(draft))
        }
        return UnsignedEvent(kind = Kinds.FILE_METADATA, createdAt = createdAt, content = content(draft), tags = tags)
    }

    private fun imeta(draft: PublicationDraft): List<String> {
        val media = draft.media
        return buildList {
            add("imeta")
            add("url ${media.url}")
            add("m ${media.mime}")
            add("x ${media.sha256}")
            add("size ${media.size}")
            dimension(media)?.let { add("dim $it") }
            media.durationSeconds?.let {
                add("duration ${seconds(it)}")
                if (it > 0) add("bitrate ${(media.size * 8 / it).toLong()}")
            }
            media.blurhash?.let { add("blurhash $it") }
            media.thumbnailUrls.forEach { add("image $it") }
            media.fallbacks.forEach { add("fallback $it") }
            if (draft.title.isNotBlank()) add("alt ${draft.title.replace('\n', ' ')}")
        }
    }

    private fun dimension(media: MediaAttachment): String? =
        if (media.width != null && media.height != null && media.width > 0 && media.height > 0) {
            "${media.width}x${media.height}"
        } else {
            null
        }

    private fun seconds(value: Double): String = String.format(Locale.ROOT, "%.3f", value)
}
