package app.unchain.feature.player

import app.unchain.core.model.BlobCopy

/**
 * Where a blob can be played from, best first: the file on this device, then every server that
 * has it, most recently confirmed first. The player walks the list when one fails.
 */
internal fun playbackSources(localLocation: String?, copies: List<BlobCopy>): List<String> {
    val local = localLocation?.let { if (it.startsWith("/")) "file://${encodePath(it)}" else it }
    val remote = copies.sortedByDescending { it.verifiedAt ?: 0 }.map { it.url }
        .filter { it.startsWith("https://") || it.startsWith("http://") }
    return (listOfNotNull(local) + remote).distinct()
}

private fun encodePath(path: String): String =
    path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

/** `media.en.vtt` → `en`. */
internal fun subtitleLanguage(fileName: String): String? =
    fileName.substringBeforeLast('.').substringAfterLast('.', "").takeIf { it.length in 2..12 }
