package app.unchain.protocol.nostr.crypto

// Ported from Athena (github.com/Lwb89dev/athena), same author.

import app.unchain.core.common.hexToBytes
import app.unchain.core.common.toHex
import app.unchain.protocol.nostr.EventId
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.UnsignedEvent
import fr.acinq.secp256k1.Secp256k1
import java.security.SecureRandom

private val random = SecureRandom()

fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

class KeyPair(privateKey: ByteArray) {
    val privateKey: ByteArray = privateKey.copyOf()

    init {
        require(privateKey.size == 32) { "a private key is 32 bytes" }
        require(Secp256k1.secKeyVerify(privateKey)) { "not a valid secp256k1 private key" }
    }

    /** x-only public key, the 32-byte form Nostr uses everywhere. */
    val publicKeyHex: String by lazy { Secp256k1.pubkeyCreate(this.privateKey).copyOfRange(1, 33).toHex() }

    fun sign(unsigned: UnsignedEvent): NostrEvent {
        val id = EventId.compute(publicKeyHex, unsigned)
        return NostrEvent(
            id = id,
            pubkey = publicKeyHex,
            createdAt = unsigned.createdAt,
            kind = unsigned.kind,
            tags = unsigned.tags,
            content = unsigned.content,
            sig = Secp256k1.signSchnorr(id.hexToBytes(), privateKey, randomBytes(32)).toHex(),
        )
    }

    /** Overwrites the key material; the object must not be used afterwards. */
    fun destroy() = privateKey.fill(0)

    override fun toString(): String = "KeyPair($publicKeyHex)"

    companion object {
        fun generate(): KeyPair {
            while (true) {
                val candidate = randomBytes(32)
                if (Secp256k1.secKeyVerify(candidate)) return KeyPair(candidate)
            }
        }
    }
}

object Schnorr {
    fun verify(idHex: String, pubkeyHex: String, signatureHex: String): Boolean = runCatching {
        Secp256k1.verifySchnorr(signatureHex.hexToBytes(), idHex.hexToBytes(), pubkeyHex.hexToBytes())
    }.getOrDefault(false)
}

/**
 * The ECDH secret NIP-44 uses: the x coordinate only, unhashed. `Secp256k1.ecdh` hashes the
 * point and therefore cannot be used here.
 */
fun ecdhSharedX(privateKey: ByteArray, peerPublicKeyXOnly: ByteArray): ByteArray {
    require(peerPublicKeyXOnly.size == 32) { "expected an x-only public key" }
    // BIP-340: an x-only key is the point with even y.
    val point = Secp256k1.pubkeyParse(byteArrayOf(0x02) + peerPublicKeyXOnly)
    return Secp256k1.pubKeyTweakMul(point, privateKey).copyOfRange(1, 33)
}
