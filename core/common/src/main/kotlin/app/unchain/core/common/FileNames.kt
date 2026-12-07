package app.unchain.core.common

/**
 * Turns an untrusted title into a safe file name: no path separators, no traversal, no control
 * or bidirectional-override characters, no reserved names, bounded length in UTF-8 bytes.
 */
object FileNames {
    private const val MAX_BYTES = 180
    private val FORBIDDEN = "\\/:*?\"<>|".toSet()
    private val BIDI = setOf(
        '‎', '‏', '‪', '‫', '‬', '‭', '‮',
        '⁦', '⁧', '⁨', '⁩', '﻿',
    )

    fun sanitize(title: String?, extension: String, fallback: String = "media"): String {
        val ext = extension(extension)
        val cleaned = buildString {
            for (char in title.orEmpty()) {
                when {
                    char in BIDI -> Unit
                    char in FORBIDDEN -> append('_')
                    char.isISOControl() || char.isWhitespace() -> append(' ')
                    else -> append(char)
                }
            }
        }
            .replace(Regex(" +"), " ")
            // A leading dot hides the file; leading/trailing dots and spaces confuse FAT and MediaStore.
            .trim(' ', '.')
        val base = truncateUtf8(cleaned.ifBlank { fallback }, MAX_BYTES - ext.length - 1).trim(' ', '.')
        return "${base.ifBlank { fallback }}.$ext"
    }

    /** A bare, lowercase, alphanumeric extension; anything else becomes "bin". */
    fun extension(raw: String): String {
        val ext = raw.substringAfterLast('.').lowercase()
        return if (ext.length in 1..8 && ext.all { it in 'a'..'z' || it in '0'..'9' }) ext else "bin"
    }

    private fun truncateUtf8(text: String, maxBytes: Int): String {
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val size = when {
                codePoint < 0x80 -> 1
                codePoint < 0x800 -> 2
                codePoint < 0x10000 -> 3
                else -> 4
            }
            if (bytes + size > maxBytes) break
            bytes += size
            index += Character.charCount(codePoint)
        }
        return text.substring(0, index)
    }
}

object MimeTypes {
    private val byExtension = mapOf(
        "mp4" to "video/mp4", "m4v" to "video/mp4", "webm" to "video/webm", "mkv" to "video/x-matroska",
        "mov" to "video/quicktime", "ts" to "video/mp2t", "avi" to "video/x-msvideo", "flv" to "video/x-flv",
        "3gp" to "video/3gpp", "ogv" to "video/ogg",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "opus" to "audio/ogg",
        "ogg" to "audio/ogg", "flac" to "audio/flac", "wav" to "audio/wav", "weba" to "audio/webm",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp",
        "gif" to "image/gif",
        "vtt" to "text/vtt", "srt" to "application/x-subrip",
    )

    fun forExtension(extension: String): String =
        byExtension[extension.lowercase()] ?: "application/octet-stream"

    fun extensionFor(mime: String): String? {
        val clean = mime.substringBefore(';').trim().lowercase()
        return when (clean) {
            "video/mp4" -> "mp4"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/mp4", "audio/x-m4a" -> "m4a"
            "audio/ogg" -> "ogg"
            else -> byExtension.entries.firstOrNull { it.value == clean }?.key
        }
    }

    /**
     * Reads the container's magic bytes. File names and server headers are untrusted, so the
     * MIME type that gets uploaded and published is derived from the content itself.
     */
    fun sniff(header: ByteArray, fileName: String = ""): String {
        fun at(offset: Int, text: String): Boolean =
            header.size >= offset + text.length && text.indices.all { header[offset + it].toInt() and 0xFF == text[it].code }

        val extension = FileNames.extension(fileName)
        return when {
            at(4, "ftyp") -> when {
                at(8, "M4A ") || extension == "m4a" -> "audio/mp4"
                at(8, "qt  ") -> "video/quicktime"
                at(8, "3gp") -> "video/3gpp"
                else -> "video/mp4"
            }
            at(0, "\u001aEß£") -> when {
                extension == "weba" -> "audio/webm"
                extension == "mkv" -> "video/x-matroska"
                else -> if (header.decodeToString().contains("webm")) "video/webm" else "video/x-matroska"
            }
            at(0, "OggS") -> if (extension == "ogv") "video/ogg" else "audio/ogg"
            at(0, "fLaC") -> "audio/flac"
            at(0, "RIFF") && at(8, "WAVE") -> "audio/wav"
            at(0, "RIFF") && at(8, "WEBP") -> "image/webp"
            at(0, "RIFF") && at(8, "AVI ") -> "video/x-msvideo"
            at(0, "FLV") -> "video/x-flv"
            at(0, "ID3") -> "audio/mpeg"
            header.size > 1 && header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() -> "image/jpeg"
            at(1, "PNG") -> "image/png"
            at(0, "GIF8") -> "image/gif"
            header.size > 1 && header[0] == 0xFF.toByte() && (header[1].toInt() and 0xF6) == 0xF0 -> "audio/aac"
            header.size > 1 && header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0 -> "audio/mpeg"
            header.size > 188 && header[0] == 0x47.toByte() && header[188] == 0x47.toByte() -> "video/mp2t"
            else -> "application/octet-stream"
        }
    }

    fun sniff(file: java.io.File): String {
        val header = ByteArray(512)
        val read = file.inputStream().use { input ->
            var offset = 0
            while (offset < header.size) {
                val count = input.read(header, offset, header.size - offset)
                if (count < 0) break
                offset += count
            }
            offset
        }
        return sniff(header.copyOf(read), file.name)
    }
}
