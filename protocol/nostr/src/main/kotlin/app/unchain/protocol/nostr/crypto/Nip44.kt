package app.unchain.protocol.nostr.crypto

// Ported from Athena (github.com/Lwb89dev/athena), same author; extended length prefix added.

import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** RFC 8439 stream cipher. `javax.crypto` only offers it from Android API 28; we support 26. */
object ChaCha20 {
    fun apply(key: ByteArray, nonce: ByteArray, data: ByteArray, counter: Int = 0): ByteArray {
        require(key.size == 32) { "ChaCha20 key must be 32 bytes" }
        require(nonce.size == 12) { "ChaCha20 nonce must be 12 bytes" }
        val state = IntArray(16)
        state[0] = 0x61707865
        state[1] = 0x3320646e
        state[2] = 0x79622d32
        state[3] = 0x6b206574
        for (i in 0 until 8) state[4 + i] = key.intLE(i * 4)
        for (i in 0 until 3) state[13 + i] = nonce.intLE(i * 4)

        val output = ByteArray(data.size)
        val block = IntArray(16)
        var offset = 0
        var blockCounter = counter
        while (offset < data.size) {
            state[12] = blockCounter
            state.copyInto(block)
            repeat(10) {
                quarter(block, 0, 4, 8, 12)
                quarter(block, 1, 5, 9, 13)
                quarter(block, 2, 6, 10, 14)
                quarter(block, 3, 7, 11, 15)
                quarter(block, 0, 5, 10, 15)
                quarter(block, 1, 6, 11, 12)
                quarter(block, 2, 7, 8, 13)
                quarter(block, 3, 4, 9, 14)
            }
            for (i in 0 until 16) block[i] += state[i]
            val take = minOf(64, data.size - offset)
            for (i in 0 until take) {
                output[offset + i] = (data[offset + i].toInt() xor (block[i / 4] ushr (8 * (i % 4)))).toByte()
            }
            offset += take
            blockCounter++
        }
        return output
    }

    private fun quarter(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
        s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 16)
        s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 12)
        s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 8)
        s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 7)
    }

    private fun ByteArray.intLE(offset: Int): Int =
        (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8) or
            ((this[offset + 2].toInt() and 0xFF) shl 16) or ((this[offset + 3].toInt() and 0xFF) shl 24)
}

private fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    parts.forEach(mac::update)
    return mac.doFinal()
}

internal fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
    require(length <= 255 * 32)
    val output = ByteArray(length)
    var block = ByteArray(0)
    var written = 0
    var counter = 1
    while (written < length) {
        block = hmacSha256(prk, block, info, byteArrayOf(counter.toByte()))
        val take = minOf(block.size, length - written)
        block.copyInto(output, written, 0, take)
        written += take
        counter++
    }
    return output
}

/** NIP-44 v2: `version(1) || nonce(32) || ciphertext || mac(32)`, base64. */
object Nip44 {
    private const val VERSION: Byte = 2
    private const val EXTENDED_THRESHOLD = 65_536

    /** Our own ceiling; the spec allows far more, but nothing we exchange comes close. */
    private const val MAX_PLAINTEXT = 1_048_576
    private val SALT = "nip44-v2".encodeToByteArray()

    fun conversationKey(privateKey: ByteArray, peerPublicKeyXOnly: ByteArray): ByteArray =
        hmacSha256(SALT, ecdhSharedX(privateKey, peerPublicKeyXOnly))

    fun encrypt(plaintext: String, conversationKey: ByteArray, nonce: ByteArray = randomBytes(32)): String {
        val bytes = plaintext.encodeToByteArray()
        require(bytes.size in 1..MAX_PLAINTEXT) { "invalid NIP-44 plaintext length" }
        require(nonce.size == 32) { "NIP-44 nonce is 32 bytes" }
        val keys = messageKeys(conversationKey, nonce)
        val ciphertext = ChaCha20.apply(keys.copyOfRange(0, 32), keys.copyOfRange(32, 44), pad(bytes))
        val mac = hmacSha256(keys.copyOfRange(44, 76), nonce, ciphertext)
        return Base64.getEncoder().encodeToString(byteArrayOf(VERSION) + nonce + ciphertext + mac)
    }

    fun decrypt(payload: String, conversationKey: ByteArray): String {
        require(payload.length >= 132 && payload[0] != '#') { "unsupported NIP-44 payload" }
        require(payload.length <= MAX_PLAINTEXT * 2) { "NIP-44 payload too large" }
        val decoded = Base64.getDecoder().decode(payload)
        require(decoded.size >= 99) { "NIP-44 payload is too short" }
        require(decoded[0] == VERSION) { "unsupported NIP-44 version" }
        val nonce = decoded.copyOfRange(1, 33)
        val ciphertext = decoded.copyOfRange(33, decoded.size - 32)
        val mac = decoded.copyOfRange(decoded.size - 32, decoded.size)
        val keys = messageKeys(conversationKey, nonce)
        // Authenticate before decrypting, in constant time.
        require(java.security.MessageDigest.isEqual(hmacSha256(keys.copyOfRange(44, 76), nonce, ciphertext), mac)) {
            "NIP-44 authentication failed"
        }
        return unpad(ChaCha20.apply(keys.copyOfRange(0, 32), keys.copyOfRange(32, 44), ciphertext))
    }

    internal fun messageKeys(conversationKey: ByteArray, nonce: ByteArray): ByteArray {
        require(conversationKey.size == 32) { "conversation key is 32 bytes" }
        return hkdfExpand(conversationKey, nonce, 76)
    }

    private fun pad(plaintext: ByteArray): ByteArray {
        val size = plaintext.size
        val prefix = if (size >= EXTENDED_THRESHOLD) {
            byteArrayOf(0, 0, (size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte())
        } else {
            byteArrayOf((size ushr 8).toByte(), size.toByte())
        }
        val out = ByteArray(prefix.size + paddedLength(size))
        prefix.copyInto(out)
        plaintext.copyInto(out, prefix.size)
        return out
    }

    private fun unpad(padded: ByteArray): String {
        require(padded.size >= 2) { "NIP-44 plaintext block is truncated" }
        fun byteAt(i: Int) = padded[i].toInt() and 0xFF
        val first = (byteAt(0) shl 8) or byteAt(1)
        val length: Int
        val prefix: Int
        if (first == 0) {
            require(padded.size >= 6) { "invalid NIP-44 padding" }
            length = (byteAt(2) shl 24) or (byteAt(3) shl 16) or (byteAt(4) shl 8) or byteAt(5)
            require(length in EXTENDED_THRESHOLD..MAX_PLAINTEXT) { "invalid NIP-44 padding" }
            prefix = 6
        } else {
            length = first
            prefix = 2
        }
        require(length >= 1 && padded.size == prefix + paddedLength(length)) { "invalid NIP-44 padding" }
        return padded.decodeToString(prefix, prefix + length)
    }

    internal fun paddedLength(length: Int): Int {
        if (length <= 32) return 32
        val nextPower = Integer.highestOneBit(length - 1) shl 1
        val chunk = if (nextPower <= 256) 32 else nextPower / 8
        return chunk * ((length - 1) / chunk + 1)
    }
}
