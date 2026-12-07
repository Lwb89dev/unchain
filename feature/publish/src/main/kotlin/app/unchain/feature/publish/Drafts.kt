package app.unchain.feature.publish

import app.unchain.core.model.BlobCopy
import app.unchain.core.model.MediaItem
import app.unchain.protocol.nostr.MediaAttachment
import app.unchain.protocol.nostr.NostrJson
import app.unchain.protocol.nostr.Provenance
import app.unchain.protocol.nostr.PublicationDraft
import app.unchain.protocol.nostr.PublicationType
import app.unchain.protocol.nostr.UnsignedEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun publicationTypes(mime: String): List<PublicationType> =
    if (mime.startsWith("video/")) PublicationType.entries else listOf(PublicationType.NOTE, PublicationType.FILE_METADATA)

internal fun defaultType(mime: String, width: Int?, height: Int?): PublicationType = when {
    !mime.startsWith("video/") -> PublicationType.NOTE
    width != null && height != null && height > width -> PublicationType.SHORT_VIDEO
    else -> PublicationType.NOTE
}

/** [primary] is the URL readers get first; the other servers become fallbacks. */
internal fun attachment(item: MediaItem?, copies: List<BlobCopy>, primary: BlobCopy, thumbnailUrl: String?) = MediaAttachment(
    url = primary.url,
    fallbacks = copies.filter { it.url != primary.url }.map { it.url }.distinct(),
    sha256 = primary.sha256,
    mime = item?.mime ?: primary.mime,
    size = item?.size ?: primary.size,
    width = item?.width,
    height = item?.height,
    durationSeconds = item?.durationSeconds,
    thumbnailUrls = listOfNotNull(thumbnailUrl),
    blurhash = item?.blurhash,
)

internal fun provenance(item: MediaItem?) = Provenance(
    originalUrl = item?.sourceUrl?.takeIf { it.startsWith("http") || it.startsWith("nostr:") },
    originalAuthor = item?.author,
    platform = item?.platform,
    originalId = item?.originalId,
    acquiredAt = item?.acquiredAt,
    license = item?.license,
)

internal fun previewJson(event: UnsignedEvent): String {
    val pretty = Json(NostrJson) { prettyPrint = true }
    val json = buildJsonObject {
        put("kind", event.kind)
        put("content", event.content)
        put("tags", buildJsonArray { event.tags.forEach { tag -> add(JsonArray(tag.map(::JsonPrimitive))) } })
    }
    return pretty.encodeToString(JsonObject.serializer(), json)
}

/** Everything known about the uploaded file, for the user to keep or reuse. */
internal fun metadataJson(draft: PublicationDraft): String {
    val pretty = Json(NostrJson) { prettyPrint = true }
    val media = draft.media
    val source = draft.provenance
    val json = buildJsonObject {
        put("title", draft.title)
        put("description", draft.text)
        put("url", media.url)
        put("fallbacks", buildJsonArray { media.fallbacks.forEach { add(it) } })
        put("sha256", media.sha256)
        put("mime", media.mime)
        put("size", media.size)
        media.width?.let { put("width", it) }
        media.height?.let { put("height", it) }
        media.durationSeconds?.let { put("duration", it) }
        media.thumbnailUrls.firstOrNull()?.let { put("thumbnail", it) }
        media.blurhash?.let { put("blurhash", it) }
        put("hashtags", buildJsonArray { draft.hashtags.forEach { add(it) } })
        draft.contentWarning?.let { put("content_warning", it) }
        put(
            "source",
            buildJsonObject {
                source.originalUrl?.let { put("url", it) }
                source.originalAuthor?.let { put("author", it) }
                source.platform?.let { put("platform", it) }
                source.originalId?.let { put("id", it) }
                source.acquiredAt?.let { put("acquired_at", it) }
                source.license?.let { put("license", it) }
            },
        )
    }
    return pretty.encodeToString(JsonObject.serializer(), json)
}
