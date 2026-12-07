package app.unchain.core.model

enum class SignerType {
    /** NIP-55 Android signer app, such as Amber. */
    EXTERNAL,
    /** NIP-46 remote signer. */
    BUNKER,
    /** Imported private key, encrypted with a Keystore key. */
    NSEC,
}

/** Public information about an identity. Secrets live only in the secret store. */
data class Account(
    val pubkey: String,
    val signerType: SignerType,
    val signerPackage: String? = null,
    val bunkerPubkey: String? = null,
    val bunkerRelays: List<String> = emptyList(),
    val name: String? = null,
    val picture: String? = null,
    val nip05: String? = null,
    val nip05Verified: Boolean = false,
    val addedAt: Long = System.currentTimeMillis(),
)
