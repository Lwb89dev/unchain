package app.unchain.engine.downloader

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.UrlPolicy
import app.unchain.core.model.Analysis
import app.unchain.core.model.DownloadEngine
import app.unchain.core.model.EngineKind
import app.unchain.core.model.MediaExtractor
import app.unchain.core.model.PlaylistEntry
import app.unchain.protocol.blossom.BlossomUri
import app.unchain.protocol.nostr.Nip19
import app.unchain.protocol.nostr.Nip19Entity
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.relay.Filter
import app.unchain.protocol.nostr.relay.NostrRelayClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val MEDIA_EXTENSIONS = setOf(
    "mp4", "m4v", "webm", "mkv", "mov", "ts", "mp3", "m4a", "aac", "ogg", "ogv", "opus", "flac", "wav", "3gp", "avi", "flv",
)

/** Finds the media a Nostr note, file event or video event points to. */
class NostrSourceResolver(
    private val relays: NostrRelayClient,
    private val defaultRelays: suspend () -> List<String>,
) {
    data class Source(val event: NostrEvent, val urls: List<String>, val title: String?)

    suspend fun resolve(uri: String): Source {
        val entity = Nip19.decode(uri) ?: throw UnchainException(ErrorCode.INVALID_URL, "not a Nostr identifier")
        val (filter, hints) = when (entity) {
            is Nip19Entity.Note -> Filter(ids = listOf(entity.eventId), limit = 1) to emptyList()
            is Nip19Entity.Event -> Filter(ids = listOf(entity.eventId), limit = 1) to entity.relays
            is Nip19Entity.Address -> Filter(
                authors = listOf(entity.pubkey),
                kinds = listOf(entity.kind),
                tags = mapOf("d" to listOf(entity.identifier)),
                limit = 1,
            ) to entity.relays
            else -> throw UnchainException(ErrorCode.UNSUPPORTED_URL, "this identifier does not point to an event")
        }
        // Relay hints come from whoever wrote the link: never let them aim at the local network.
        val safeHints = hints.mapNotNull(UrlPolicy::normalizeRelay)
            .filterNot { UrlPolicy.isLocalHost(UrlPolicy.hostOf(it).orEmpty()) }
            .take(3)
        val event = relays.query(listOf(filter), (safeHints + defaultRelays()).distinct()).firstOrNull()
            ?: throw UnchainException(ErrorCode.NOT_FOUND, "no relay returned this event")
        val urls = mediaUrls(event)
        if (urls.isEmpty()) throw UnchainException(ErrorCode.UNSUPPORTED_URL, "this event has no downloadable media")
        return Source(event, urls, event.tag("title") ?: event.tag("alt"))
    }

    fun mediaUrls(event: NostrEvent): List<String> {
        val fromImeta = event.tags.filter { it.firstOrNull() == "imeta" }.mapNotNull { tag ->
            val fields = tag.drop(1).associate { it.substringBefore(' ') to it.substringAfter(' ', "") }
            val mime = fields["m"].orEmpty()
            fields["url"]?.takeIf { mime.isEmpty() || mime.startsWith("video/") || mime.startsWith("audio/") || "mpegurl" in mime.lowercase() }
        }
        val fromUrlTag = if (event.kind == 1063) event.tagValues("url") else emptyList()
        val fromContent = UrlPolicy.extract(event.content, 20).filter { url ->
            url.substringBefore('?').substringAfterLast('.').lowercase() in MEDIA_EXTENSIONS
        }
        return (fromImeta + fromUrlTag + fromContent)
            .mapNotNull(UrlPolicy::accept)
            .filter { it.startsWith("http") }
            .filterNot { UrlPolicy.isLocalHost(UrlPolicy.hostOf(it).orEmpty()) }
            .distinct()
            .take(20)
    }
}

/**
 * Decides which engine understands a URL. There is deliberately no list of allowed sites:
 * whatever is not obviously a file, a manifest or a blob goes to yt-dlp and its extractors.
 */
class ExtractorRouter(
    private val engines: Map<EngineKind, DownloadEngine>,
    private val nostr: NostrSourceResolver,
) : MediaExtractor {

    fun engine(kind: EngineKind): DownloadEngine =
        engines[kind] ?: throw UnchainException(ErrorCode.UNSUPPORTED_URL, "no engine for $kind")

    fun classify(url: String): EngineKind {
        if (url.startsWith("blossom:", ignoreCase = true)) return EngineKind.BLOSSOM
        if (url.startsWith("content:")) return EngineKind.LOCAL_FILE
        val parsed = url.toHttpUrlOrNull() ?: return EngineKind.YTDLP
        val last = parsed.pathSegments.lastOrNull().orEmpty().lowercase()
        val extension = last.substringAfterLast('.', "")
        return when {
            extension == "m3u8" -> EngineKind.HLS
            extension == "mpd" -> EngineKind.DASH
            parsed.pathSegments.size == 1 && BlossomUri.hashInUrl(last) != null &&
                last.substringBefore('.').length == 64 -> EngineKind.BLOSSOM
            extension in MEDIA_EXTENSIONS -> EngineKind.DIRECT_HTTP
            else -> EngineKind.YTDLP
        }
    }

    override suspend fun analyze(url: String): Analysis {
        val accepted = if (url.startsWith("content:")) {
            url
        } else {
            UrlPolicy.accept(url) ?: throw UnchainException(ErrorCode.INVALID_URL, "only web, Blossom and Nostr links are accepted")
        }
        if (accepted.startsWith("nostr:")) return analyzeNostr(accepted)
        val kind = classify(accepted)
        return try {
            engine(kind).analyze(accepted)
        } catch (error: UnchainException) {
            val fallback = when {
                // A page that merely looks like a file, or a 64-hex name that is not a blob.
                kind == EngineKind.DIRECT_HTTP && error.code == ErrorCode.UNSUPPORTED_URL -> EngineKind.YTDLP
                kind == EngineKind.BLOSSOM && accepted.startsWith("http") && error.code == ErrorCode.NOT_FOUND -> EngineKind.YTDLP
                // A media file behind a URL without an extension.
                kind == EngineKind.YTDLP && error.code == ErrorCode.UNSUPPORTED_URL -> EngineKind.DIRECT_HTTP
                else -> null
            } ?: throw error
            try {
                engine(fallback).analyze(accepted)
            } catch (second: UnchainException) {
                throw error
            }
        }
    }

    private suspend fun analyzeNostr(uri: String): Analysis {
        val source = nostr.resolve(uri)
        val title = source.title ?: source.event.content.lineSequence().firstOrNull()?.take(80)
        if (source.urls.size > 1 && source.event.kind == 1) {
            return Analysis.Playlist(uri, title.orEmpty(), "Nostr", source.urls.map { PlaylistEntry(it) })
        }
        // Several URLs in a video event are renditions or mirrors of one video: take the first that works.
        var failure: UnchainException? = null
        for (url in source.urls) {
            try {
                val result = analyze(url)
                if (result !is Analysis.Single) return result
                return Analysis.Single(
                    result.info.copy(
                        title = title?.takeIf { it.isNotBlank() } ?: result.info.title,
                        author = result.info.author ?: Nip19.npub(source.event.pubkey),
                        platform = "Nostr",
                        webpageUrl = uri,
                        id = source.event.id,
                        description = source.event.content.take(4_000),
                        publishedAt = source.event.createdAt,
                    ),
                )
            } catch (error: UnchainException) {
                failure = error
            }
        }
        throw failure ?: UnchainException(ErrorCode.NOT_FOUND)
    }
}
