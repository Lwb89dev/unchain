package app.unchain.protocol.nostr.signer

import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.UnsignedEvent
import app.unchain.protocol.nostr.crypto.KeyPair
import app.unchain.protocol.nostr.crypto.Nip44
import app.unchain.core.common.hexToBytes

/**
 * Whoever holds the user's key. Implementations throw [app.unchain.core.common.UnchainException]
 * with SIGNATURE_REJECTED, SIGNATURE_TIMEOUT or SIGNER_UNAVAILABLE, and only ever return events
 * whose signature has been verified against [pubkey].
 */
interface NostrSigner {
    val pubkey: String

    suspend fun sign(event: UnsignedEvent): NostrEvent

    suspend fun nip44Encrypt(plaintext: String, peer: String): String

    suspend fun nip44Decrypt(ciphertext: String, peer: String): String

    /** Releases connections or key material. */
    fun close() {}
}

/** A key imported by the user (`nsec`). Offered, but the external signers are preferred. */
class LocalKeySigner(private val keys: KeyPair) : NostrSigner {
    override val pubkey: String get() = keys.publicKeyHex

    override suspend fun sign(event: UnsignedEvent): NostrEvent = keys.sign(event)

    override suspend fun nip44Encrypt(plaintext: String, peer: String): String =
        Nip44.encrypt(plaintext, Nip44.conversationKey(keys.privateKey, peer.hexToBytes()))

    override suspend fun nip44Decrypt(ciphertext: String, peer: String): String =
        Nip44.decrypt(ciphertext, Nip44.conversationKey(keys.privateKey, peer.hexToBytes()))

    override fun close() = keys.destroy()
}
