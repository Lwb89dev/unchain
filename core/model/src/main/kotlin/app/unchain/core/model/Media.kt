package app.unchain.core.model

import kotlinx.serialization.Serializable

enum class EngineKind { YTDLP, DIRECT_HTTP, HLS, DASH, BLOSSOM, LOCAL_FILE }

enum class MediaKind { VIDEO, AUDIO }

@Serializable
data class FormatInfo(
    val id: String,
    val extension: String,
    val width: Int? = null,
    val height: Int? = null,
    val fps: Double? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val totalBitrateKbps: Double? = null,
    /** Exact size reported by the source. */
    val size: Long? = null,
    /** Estimate reported by the source; shown as approximate. Never computed by us. */
    val approximateSize: Long? = null,
    val language: String? = null,
    val note: String? = null,
) {
    val hasVideo: Boolean get() = videoCodec != null || height != null
    val hasAudio: Boolean get() = audioCodec != null
}

@Serializable
data class SubtitleTrack(val language: String, val name: String? = null, val automatic: Boolean = false)

/** What is known about a source before downloading it. All of it is untrusted text. */
@Serializable
data class MediaInfo(
    val sourceUrl: String,
    val engine: EngineKind,
    val title: String,
    val webpageUrl: String? = null,
    val id: String? = null,
    val author: String? = null,
    val platform: String? = null,
    val description: String? = null,
    val durationSeconds: Double? = null,
    val publishedAt: Long? = null,
    val thumbnailUrl: String? = null,
    val formats: List<FormatInfo> = emptyList(),
    val subtitles: List<SubtitleTrack> = emptyList(),
    val playlistTitle: String? = null,
    val license: String? = null,
    val isLive: Boolean = false,
)

@Serializable
data class PlaylistEntry(val url: String, val title: String? = null, val durationSeconds: Double? = null)

sealed interface Analysis {
    data class Single(val info: MediaInfo) : Analysis
    data class Playlist(val url: String, val title: String, val platform: String?, val entries: List<PlaylistEntry>) : Analysis
}

/** An item of the offline library. */
data class MediaItem(
    val id: Long = 0,
    val kind: MediaKind,
    /** Editable by the user; [originalTitle] and the other source fields are not. */
    val title: String,
    val originalTitle: String,
    val description: String? = null,
    val author: String? = null,
    val platform: String? = null,
    val sourceUrl: String? = null,
    val originalId: String? = null,
    val license: String? = null,
    /** The full extraction result, kept so provenance survives the source disappearing. */
    val originalMetadata: String? = null,
    val publishedAt: Long? = null,
    val acquiredAt: Long,
    val durationSeconds: Double? = null,
    val width: Int? = null,
    val height: Int? = null,
    val size: Long,
    val mime: String,
    val sha256: String,
    /** `content://` URI, or an absolute path inside app storage. */
    val location: String,
    val fileName: String,
    val thumbnailPath: String? = null,
    val blurhash: String? = null,
    val favorite: Boolean = false,
    val tags: List<String> = emptyList(),
    val positionMillis: Long = 0,
)

data class MediaCollection(val id: Long, val name: String, val itemCount: Int = 0)

enum class LibrarySort { NEWEST, OLDEST, LARGEST, LONGEST, TITLE }

enum class UploadFilter { ANY, UPLOADED, NOT_UPLOADED }

data class LibraryQuery(
    val text: String = "",
    val kind: MediaKind? = null,
    val favoritesOnly: Boolean = false,
    val platform: String? = null,
    val collectionId: Long? = null,
    val tag: String? = null,
    val upload: UploadFilter = UploadFilter.ANY,
    val sort: LibrarySort = LibrarySort.NEWEST,
)

/** One copy of a blob on one server, as last seen by us. */
data class BlobCopy(
    val sha256: String,
    val server: String,
    val url: String,
    val size: Long,
    val mime: String,
    val uploadedAt: Long,
    val ownerPubkey: String,
    /** Last time the server confirmed it still has the blob. */
    val verifiedAt: Long? = null,
    val fileName: String? = null,
    val thumbnailUrl: String? = null,
)

data class PublicationRecord(
    val id: Long = 0,
    val sha256: String,
    val eventId: String,
    val kind: Int,
    val pubkey: String,
    val createdAt: Long,
    val eventJson: String,
    val accepted: List<String>,
    val rejected: List<String>,
)
