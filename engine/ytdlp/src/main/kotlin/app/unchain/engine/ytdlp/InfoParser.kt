package app.unchain.engine.ytdlp

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.UrlPolicy
import app.unchain.core.model.Analysis
import app.unchain.core.model.EngineKind
import app.unchain.core.model.FormatInfo
import app.unchain.core.model.MediaInfo
import app.unchain.core.model.PlaylistEntry
import app.unchain.core.model.SubtitleTrack
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Reads yt-dlp's info dictionary. Every value is whatever a remote page said: bound it all. */
object InfoParser {

    private const val MAX_TITLE = 300
    private const val MAX_TEXT = 8_000
    private const val MAX_FORMATS = 150

    private fun JsonObject.primitive(key: String): JsonPrimitive? =
        (this[key] as? JsonPrimitive)?.takeIf { it.content != "null" || it.isString }

    private fun JsonObject.text(key: String, max: Int = MAX_TITLE): String? =
        primitive(key)?.content?.trim()?.takeIf { it.isNotEmpty() }?.take(max)

    private fun JsonObject.number(key: String): Double? = primitive(key)?.doubleOrNull?.takeIf { it.isFinite() && it >= 0 }
    private fun JsonObject.long(key: String): Long? = primitive(key)?.longOrNull ?: number(key)?.toLong()
    private fun JsonObject.web(key: String): String? =
        text(key, 4_000)?.let(UrlPolicy::accept)?.takeIf { it.startsWith("http") }

    private fun JsonObject.codec(key: String): String? = text(key, 40)?.takeIf { it != "none" }

    fun parse(info: JsonObject, requestedUrl: String): Analysis {
        val type = info.text("_type")
        if (type == "playlist" || type == "multi_video") return playlist(info, requestedUrl)
        return Analysis.Single(single(info, requestedUrl))
    }

    fun single(info: JsonObject, requestedUrl: String): MediaInfo {
        val rawFormats = (info["formats"] as? JsonArray)?.filterIsInstance<JsonObject>()
            // A site with one rendition describes it in the top level dictionary.
            ?: listOfNotNull(info.takeIf { it["url"] != null || it["ext"] != null })
        val drm = rawFormats.count { it.primitive("has_drm")?.booleanOrNull == true }
        val allProtected = if (rawFormats.isEmpty()) info.primitive("_has_drm")?.booleanOrNull == true else drm == rawFormats.size
        if (allProtected) throw UnchainException(ErrorCode.DRM_PROTECTED)
        val formats = rawFormats
            .filter { it.primitive("has_drm")?.booleanOrNull != true }
            .mapNotNull(::format)
            .takeLast(MAX_FORMATS)
        val liveStatus = info.text("live_status")
        return MediaInfo(
            sourceUrl = requestedUrl,
            engine = EngineKind.YTDLP,
            title = info.text("title") ?: info.text("id") ?: UrlPolicy.hostOf(requestedUrl).orEmpty(),
            webpageUrl = info.web("webpage_url") ?: requestedUrl,
            id = info.text("id"),
            author = info.text("uploader") ?: info.text("channel") ?: info.text("creator"),
            platform = info.text("extractor_key")?.takeIf { it != "Generic" } ?: UrlPolicy.hostOf(requestedUrl),
            description = info.text("description", MAX_TEXT),
            durationSeconds = info.number("duration"),
            publishedAt = info.long("timestamp") ?: info.long("release_timestamp") ?: date(info.text("upload_date")),
            thumbnailUrl = info.web("thumbnail"),
            formats = formats,
            subtitles = subtitles(info["subtitles"], false) + subtitles(info["automatic_captions"], true),
            playlistTitle = info.text("playlist_title") ?: info.text("playlist"),
            license = info.text("license"),
            isLive = info.primitive("is_live")?.booleanOrNull == true || liveStatus == "is_live" || liveStatus == "is_upcoming",
        )
    }

    private fun playlist(info: JsonObject, requestedUrl: String): Analysis {
        val entries = (info["entries"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val parsed = entries.mapNotNull { entry ->
            val url = entry.web("url") ?: entry.web("webpage_url") ?: return@mapNotNull null
            PlaylistEntry(url, entry.text("title"), entry.number("duration"))
        }.distinctBy { it.url }.take(YtDlpOptions.MAX_PLAYLIST_ENTRIES)
        if (parsed.isEmpty()) throw UnchainException(ErrorCode.NOT_FOUND, "the playlist is empty")
        // A page with a single embedded video is not a playlist worth showing.
        if (parsed.size == 1 && entries.size == 1 && entries[0]["formats"] != null) {
            return Analysis.Single(single(entries[0], requestedUrl))
        }
        return Analysis.Playlist(
            url = requestedUrl,
            title = info.text("title") ?: UrlPolicy.hostOf(requestedUrl).orEmpty(),
            platform = info.text("extractor_key"),
            entries = parsed,
        )
    }

    private fun format(format: JsonObject): FormatInfo? {
        val extension = format.text("ext", 12) ?: return null
        // Storyboards are thumbnails strips, not media.
        if (extension == "mhtml") return null
        return FormatInfo(
            id = format.text("format_id", 80) ?: "0",
            extension = extension,
            width = format.long("width")?.toInt(),
            height = format.long("height")?.toInt(),
            fps = format.number("fps"),
            videoCodec = format.codec("vcodec"),
            audioCodec = format.codec("acodec"),
            totalBitrateKbps = format.number("tbr"),
            size = format.long("filesize"),
            approximateSize = format.long("filesize_approx"),
            language = format.text("language", 20),
            note = format.text("format_note", 60),
        )
    }

    private fun subtitles(element: Any?, automatic: Boolean): List<SubtitleTrack> {
        val map = element as? JsonObject ?: return emptyList()
        return map.entries
            .filter { it.key != "live_chat" && it.key.length <= 20 }
            // Hundreds of machine translations are noise: keep the original-language ones.
            .filter { !automatic || it.key.endsWith("-orig") || map.size <= 10 }
            .take(80)
            .map { (language, tracks) ->
                val name = ((tracks as? JsonArray)?.firstOrNull() as? JsonObject)?.text("name", 60)
                SubtitleTrack(language, name, automatic)
            }
    }

    private fun date(value: String?): Long? = value?.let {
        runCatching { LocalDate.parse(it, DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay(ZoneOffset.UTC).toEpochSecond() }.getOrNull()
    }

    private fun JsonArray?.orEmpty(): JsonArray = this ?: JsonArray(emptyList())
}
