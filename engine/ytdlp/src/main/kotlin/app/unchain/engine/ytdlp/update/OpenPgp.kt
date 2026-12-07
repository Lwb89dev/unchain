package app.unchain.engine.ytdlp.update

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/**
 * Just enough OpenPGP (RFC 4880) to check a detached RSA signature over a file. Anything it does
 * not understand fails verification.
 */
object OpenPgp {

    private data class Packet(val tag: Int, val body: ByteArray)

    private class Reader(private val data: ByteArray) {
        var position = 0
        val remaining get() = data.size - position
        fun byte(): Int = data[position++].toInt() and 0xff
        fun bytes(count: Int): ByteArray {
            require(count in 0..remaining) { "truncated OpenPGP data" }
            return data.copyOfRange(position, position + count).also { position += count }
        }
        fun number(count: Int): Int = bytes(count).fold(0) { total, b -> (total shl 8) or (b.toInt() and 0xff) }
        fun mpi(): ByteArray = bytes((number(2) + 7) / 8)
    }

    private fun dearmor(data: ByteArray): ByteArray {
        val text = String(data, Charsets.ISO_8859_1)
        if (!text.trimStart().startsWith("-----BEGIN PGP")) return data
        val body = text.lineSequence().map { it.trim() }
            .dropWhile { !it.startsWith("-----BEGIN PGP") }.drop(1)
            // Armor headers end at the first empty line.
            .dropWhile { it.isNotEmpty() }.drop(1)
            .takeWhile { !it.startsWith("-----END PGP") && !it.startsWith("=") }
            .joinToString("")
        return Base64.getDecoder().decode(body)
    }

    private fun packets(data: ByteArray): List<Packet> {
        val reader = Reader(dearmor(data))
        val result = mutableListOf<Packet>()
        while (reader.remaining > 0) {
            val header = reader.byte()
            require(header and 0x80 != 0) { "not an OpenPGP packet" }
            val tag: Int
            val length: Int
            if (header and 0x40 != 0) {
                tag = header and 0x3f
                val first = reader.byte()
                length = when {
                    first < 192 -> first
                    first < 224 -> ((first - 192) shl 8) + reader.byte() + 192
                    first == 255 -> reader.number(4)
                    else -> error("partial packet lengths are not supported")
                }
            } else {
                tag = (header shr 2) and 0x0f
                length = when (header and 0x03) {
                    0 -> reader.number(1)
                    1 -> reader.number(2)
                    2 -> reader.number(4)
                    else -> error("indeterminate packet lengths are not supported")
                }
            }
            result.add(Packet(tag, reader.bytes(length)))
        }
        return result
    }

    /** The RSA keys (primary and subkeys) found in an exported public key. */
    fun publicKeys(data: ByteArray): List<PublicKey> = packets(data)
        .filter { it.tag == 6 || it.tag == 14 }
        .mapNotNull { packet ->
            val reader = Reader(packet.body)
            if (reader.byte() != 4) return@mapNotNull null
            reader.bytes(4)
            if (reader.byte() !in setOf(1, 3)) return@mapNotNull null
            val modulus = BigInteger(1, reader.mpi())
            val exponent = BigInteger(1, reader.mpi())
            if (modulus.bitLength() < 2048) return@mapNotNull null
            KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent))
        }

    /** True only if [signature] is a valid detached signature of [data] by one of [keys]. */
    fun verify(data: ByteArray, signature: ByteArray, keys: List<PublicKey>): Boolean = runCatching {
        packets(signature).filter { it.tag == 2 }.any { packet -> verifyPacket(data, packet.body, keys) }
    }.getOrDefault(false)

    private fun verifyPacket(data: ByteArray, body: ByteArray, keys: List<PublicKey>): Boolean {
        val reader = Reader(body)
        val version = reader.byte()
        val type = reader.byte()
        val keyAlgorithm = reader.byte()
        val hashAlgorithm = reader.byte()
        // Version 4, over binary data, RSA.
        if (version != 4 || type != 0x00 || keyAlgorithm !in setOf(1, 3)) return false
        val name = when (hashAlgorithm) {
            8 -> "SHA256withRSA"
            9 -> "SHA384withRSA"
            10 -> "SHA512withRSA"
            else -> return false
        }
        reader.bytes(reader.number(2))
        val hashedLength = reader.position
        reader.bytes(reader.number(2))
        reader.bytes(2)
        val value = reader.mpi()

        val trailer = ByteArrayOutputStream().apply {
            write(body, 0, hashedLength)
            write(4)
            write(0xff)
            for (shift in intArrayOf(24, 16, 8, 0)) write((hashedLength ushr shift) and 0xff)
        }.toByteArray()

        return keys.any { key ->
            val size = ((key as java.security.interfaces.RSAPublicKey).modulus.bitLength() + 7) / 8
            if (value.size > size) return@any false
            val padded = ByteArray(size - value.size) + value
            Signature.getInstance(name).run {
                initVerify(key)
                update(data)
                update(trailer)
                verify(padded)
            }
        }
    }
}
