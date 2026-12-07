package app.unchain.core.common

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

private val HEX_DIGITS = "0123456789abcdef".toCharArray()

fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    for (i in indices) {
        val value = this[i].toInt() and 0xFF
        out[i * 2] = HEX_DIGITS[value ushr 4]
        out[i * 2 + 1] = HEX_DIGITS[value and 0x0F]
    }
    return String(out)
}

fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "hex string must have an even length" }
    return ByteArray(length / 2) { i ->
        val high = Character.digit(this[i * 2], 16)
        val low = Character.digit(this[i * 2 + 1], 16)
        require(high >= 0 && low >= 0) { "not a hex string" }
        ((high shl 4) or low).toByte()
    }
}

fun String.isHex64(): Boolean = length == 64 && all { it in '0'..'9' || it in 'a'..'f' }

fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

object Sha256 {
    private const val BUFFER = 256 * 1024

    /** Streams [input] through SHA-256 with a fixed buffer; never holds the content in memory. */
    fun of(input: InputStream, onProgress: (Long) -> Unit = {}): Digest {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
            total += read
            onProgress(total)
        }
        return Digest(digest.digest().toHex(), total)
    }

    fun of(file: File, onProgress: (Long) -> Unit = {}): Digest = file.inputStream().use { of(it, onProgress) }

    data class Digest(val hex: String, val size: Long)
}
