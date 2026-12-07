package app.unchain.feature.blossom

import app.unchain.core.model.BlobCopy

internal enum class BlobFilter { ALL, VIDEO, AUDIO, IMAGE, OTHER }

internal enum class BlobSort { NEWEST, LARGEST, NAME }

/** One file and every server known to hold it. */
internal data class BlobGroup(val sha256: String, val copies: List<BlobCopy>) {
    val size: Long get() = copies.maxOf { it.size }
    val mime: String get() = copies.firstOrNull { it.mime != "application/octet-stream" }?.mime ?: copies.first().mime
    val uploadedAt: Long get() = copies.maxOf { it.uploadedAt }
    val name: String? get() = copies.firstNotNullOfOrNull { it.fileName }
}

internal fun groupBlobs(
    copies: List<BlobCopy>,
    owner: String,
    server: String?,
    search: String,
    filter: BlobFilter,
    sort: BlobSort,
    names: Map<String, String> = emptyMap(),
): List<BlobGroup> {
    val term = search.trim()
    val groups = copies.asSequence()
        // Only this identity's files: accounts are never mixed.
        .filter { it.ownerPubkey == owner }
        .groupBy { it.sha256 }
        .map { (hash, list) -> BlobGroup(hash, list) }
        .filter { group -> server == null || group.copies.any { it.server == server } }
        .filter { group ->
            val type = group.mime.substringBefore('/')
            when (filter) {
                BlobFilter.ALL -> true
                BlobFilter.VIDEO -> type == "video"
                BlobFilter.AUDIO -> type == "audio"
                BlobFilter.IMAGE -> type == "image"
                BlobFilter.OTHER -> type !in setOf("video", "audio", "image")
            }
        }
        .filter { group ->
            term.isEmpty() || group.sha256.startsWith(term, ignoreCase = true) ||
                (names[group.sha256] ?: group.name).orEmpty().contains(term, ignoreCase = true) ||
                group.mime.contains(term, ignoreCase = true)
        }
    return when (sort) {
        BlobSort.NEWEST -> groups.sortedByDescending { it.uploadedAt }
        BlobSort.LARGEST -> groups.sortedByDescending { it.size }
        BlobSort.NAME -> groups.sortedBy { (names[it.sha256] ?: it.name ?: it.sha256).lowercase() }
    }
}
