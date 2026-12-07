package app.unchain.protocol.nostr

// Bech32 codec ported from Athena (github.com/Lwb89dev/athena), same author.

import app.unchain.core.common.toHex

/** BIP-173 bech32 without the 90-character cap, as every Nostr implementation does. */
object Bech32 {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private const val MAX_LENGTH = 5_000

    fun encode(hrp: String, data: ByteArray): String {
        val words = convertBits(data, 8, 5, pad = true) ?: error("unreachable")
        val values = expand(hrp) + words.map { it.toInt() } + List(6) { 0 }
        val mod = polymod(values) xor 1
        val checksum = ByteArray(6) { ((mod ushr (5 * (5 - it))) and 31).toByte() }
        return hrp + "1" + (words + checksum).map { CHARSET[it.toInt()] }.joinToString("")
    }

    fun decode(input: String): Pair<String, ByteArray>? {
        if (input.length > MAX_LENGTH) return null
        if (input != input.lowercase() && input != input.uppercase()) return null
        val text = input.lowercase()
        val separator = text.lastIndexOf('1')
        if (separator < 1 || separator + 7 > text.length) return null
        val hrp = text.substring(0, separator)
        val words = ByteArray(text.length - separator - 1)
        for (i in words.indices) {
            val index = CHARSET.indexOf(text[separator + 1 + i])
            if (index < 0) return null
            words[i] = index.toByte()
        }
        if (polymod(expand(hrp) + words.map { it.toInt() }) != 1) return null
        val payload = convertBits(words.copyOfRange(0, words.size - 6), 5, 8, pad = false) ?: return null
        return hrp to payload
    }

    private fun expand(hrp: String): List<Int> = hrp.map { it.code ushr 5 } + 0 + hrp.map { it.code and 31 }

    private fun polymod(values: List<Int>): Int {
        val generators = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)
        var checksum = 1
        for (value in values) {
            val top = checksum ushr 25
            checksum = ((checksum and 0x1ffffff) shl 5) xor value
            for (i in generators.indices) if ((top ushr i) and 1 == 1) checksum = checksum xor generators[i]
        }
        return checksum
    }

    private fun convertBits(data: ByteArray, from: Int, to: Int, pad: Boolean): ByteArray? {
        var accumulator = 0
        var bits = 0
        val out = ArrayList<Byte>(data.size * from / to + 2)
        val max = (1 shl to) - 1
        for (byte in data) {
            accumulator = ((accumulator shl from) or (byte.toInt() and 0xFF)) and 0xFFFF
            bits += from
            while (bits >= to) {
                bits -= to
                out.add(((accumulator ushr bits) and max).toByte())
            }
        }
        if (pad) {
            if (bits > 0) out.add(((accumulator shl (to - bits)) and max).toByte())
        } else if (bits >= from || ((accumulator shl (to - bits)) and max) != 0) {
            return null
        }
        return out.toByteArray()
    }
}

/** NIP-19 identifiers. */
sealed interface Nip19Entity {
    data class Npub(val pubkey: String) : Nip19Entity
    class Nsec(val privateKey: ByteArray) : Nip19Entity
    data class Note(val eventId: String) : Nip19Entity
    data class Profile(val pubkey: String, val relays: List<String>) : Nip19Entity
    data class Event(val eventId: String, val relays: List<String>, val author: String?, val kind: Int?) : Nip19Entity
    data class Address(val identifier: String, val pubkey: String, val kind: Int, val relays: List<String>) : Nip19Entity
}

object Nip19 {
    private const val SPECIAL = 0
    private const val RELAY = 1
    private const val AUTHOR = 2
    private const val KIND = 3

    fun npub(pubkeyHex: String): String = Bech32.encode("npub", pubkeyHex.hex())

    fun nsec(privateKey: ByteArray): String = Bech32.encode("nsec", privateKey)

    fun note(eventId: String): String = Bech32.encode("note", eventId.hex())

    fun nevent(eventId: String, relays: List<String> = emptyList(), author: String? = null, kind: Int? = null): String {
        val out = mutableListOf<Byte>()
        out.tlv(SPECIAL, eventId.hex())
        relays.take(3).forEach { out.tlv(RELAY, it.encodeToByteArray()) }
        author?.let { out.tlv(AUTHOR, it.hex()) }
        kind?.let { out.tlv(KIND, it.bigEndian()) }
        return Bech32.encode("nevent", out.toByteArray())
    }

    fun naddr(identifier: String, pubkey: String, kind: Int, relays: List<String> = emptyList()): String {
        val out = mutableListOf<Byte>()
        out.tlv(SPECIAL, identifier.encodeToByteArray())
        relays.take(3).forEach { out.tlv(RELAY, it.encodeToByteArray()) }
        out.tlv(AUTHOR, pubkey.hex())
        out.tlv(KIND, kind.bigEndian())
        return Bech32.encode("naddr", out.toByteArray())
    }

    fun decode(input: String): Nip19Entity? {
        val (hrp, data) = Bech32.decode(input.trim().removePrefix("nostr:")) ?: return null
        return when (hrp) {
            "npub" -> data.takeIf { it.size == 32 }?.let { Nip19Entity.Npub(it.toHex()) }
            "nsec" -> data.takeIf { it.size == 32 }?.let { Nip19Entity.Nsec(it) }
            "note" -> data.takeIf { it.size == 32 }?.let { Nip19Entity.Note(it.toHex()) }
            "nprofile", "nevent", "naddr" -> decodeTlv(hrp, data)
            else -> null
        }
    }

    /** Accepts `npub1…`, `nprofile1…` or 64 hex characters and returns the hex key. */
    fun parsePubkey(input: String): String? {
        val text = input.trim()
        if (text.length == 64 && text.all { Character.digit(it, 16) >= 0 }) return text.lowercase()
        return when (val entity = decode(text)) {
            is Nip19Entity.Npub -> entity.pubkey
            is Nip19Entity.Profile -> entity.pubkey
            else -> null
        }
    }

    private fun decodeTlv(hrp: String, data: ByteArray): Nip19Entity? {
        var special: ByteArray? = null
        var author: String? = null
        var kind: Int? = null
        val relays = mutableListOf<String>()
        var offset = 0
        while (offset + 2 <= data.size) {
            val type = data[offset].toInt() and 0xFF
            val length = data[offset + 1].toInt() and 0xFF
            val start = offset + 2
            if (start + length > data.size) return null
            val value = data.copyOfRange(start, start + length)
            when (type) {
                SPECIAL -> special = value
                RELAY -> relays.add(value.decodeToString())
                AUTHOR -> if (value.size == 32) author = value.toHex()
                KIND -> if (value.size == 4) kind = value.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }
            }
            offset = start + length
        }
        val main = special ?: return null
        return when (hrp) {
            "nprofile" -> main.takeIf { it.size == 32 }?.let { Nip19Entity.Profile(it.toHex(), relays) }
            "nevent" -> main.takeIf { it.size == 32 }?.let { Nip19Entity.Event(it.toHex(), relays, author, kind) }
            else -> if (author != null && kind != null) {
                Nip19Entity.Address(main.decodeToString(), author, kind, relays)
            } else {
                null
            }
        }
    }

    private fun MutableList<Byte>.tlv(type: Int, value: ByteArray) {
        require(value.size <= 255) { "TLV value too long" }
        add(type.toByte())
        add(value.size.toByte())
        value.forEach { add(it) }
    }

    private fun Int.bigEndian() = byteArrayOf((this ushr 24).toByte(), (this ushr 16).toByte(), (this ushr 8).toByte(), toByte())
}
