package app.unchain.core.model

import app.unchain.protocol.blossom.BlobDescriptor
import app.unchain.protocol.blossom.ServerCapabilities
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.PublicationDraft
import app.unchain.protocol.nostr.relay.RelayAck
import kotlinx.coroutines.flow.StateFlow

data class PublicationResult(val event: NostrEvent, val acks: List<RelayAck>) {
    val accepted: Boolean get() = acks.any { it.accepted }
}

interface PublicationManager {
    /** Signs and sends. Never uploads anything: a failed publication can simply be repeated. */
    suspend fun publish(draft: PublicationDraft, ownerPubkey: String, relays: List<String>): PublicationResult

    /** Sends an already signed publication again, without asking the signer. */
    suspend fun republish(event: NostrEvent, relays: List<String>): PublicationResult
}

data class ServerCheck(val reachable: Boolean, val capabilities: ServerCapabilities?, val detail: String?)

/** Management of the user's own blobs on their servers. */
interface BlossomManager {
    suspend fun test(server: String): ServerCheck

    /** Lists the identity's blobs on a server and refreshes what is stored locally. */
    suspend fun list(server: String, ownerPubkey: String): List<BlobDescriptor>

    /** Checks a stored copy; false when the server no longer has it. */
    suspend fun verify(copy: BlobCopy): Boolean

    suspend fun delete(server: String, sha256: String, ownerPubkey: String)

    /** Uploads a small companion picture (a video's thumbnail) and returns its URL. */
    suspend fun uploadImage(file: java.io.File, ownerPubkey: String, server: String): String

    /** Server-to-server when supported, otherwise through the local copy. */
    suspend fun mirror(copy: BlobCopy, targetServer: String): BlobCopy

    /** Reads the identity's published kind 10063 list. Null when none was found. */
    suspend fun publishedServers(ownerPubkey: String): List<String>?

    /** Publishes the list, keeping tags other clients put there. */
    suspend fun publishServers(ownerPubkey: String, servers: List<String>): PublicationResult
}

sealed interface LoginProgress {
    data class WaitingForSigner(val connectionUri: String) : LoginProgress
    data class ApprovalRequired(val url: String) : LoginProgress
}

data class InstalledSigner(val packageName: String, val label: String)

interface LoginService {
    fun installedSigners(): List<InstalledSigner>
    suspend fun loginWithSignerApp(packageName: String): Account
    suspend fun loginWithBunker(uri: String, onProgress: (LoginProgress) -> Unit): Account

    /** Client-initiated pairing: shows a `nostrconnect://` URI and waits for the signer. */
    suspend fun loginWithNostrConnect(relays: List<String>, onProgress: (LoginProgress) -> Unit): Account
    suspend fun loginWithSecretKey(secret: String): Account
    suspend fun logout(pubkey: String)
    suspend fun refreshProfile(pubkey: String)

    /** Publishes the NIP-65 relay list. */
    suspend fun publishRelayList(pubkey: String): PublicationResult
}

data class EngineVersion(val ytDlp: String, val bundled: String, val canRollback: Boolean, val updatesSupported: Boolean)

data class EngineDiagnostics(val python: String, val ytDlp: String, val javaScript: String, val ffmpeg: String)

interface EngineManager {
    val updating: StateFlow<Boolean>
    suspend fun version(): EngineVersion
    suspend fun diagnostics(): EngineDiagnostics

    /** Version available on the chosen channel, or null when already current. */
    suspend fun checkForUpdate(): String?
    suspend fun installUpdate(): String
    suspend fun rollback(): String
}

/** Everything a screen may use. The app module provides the implementation. */
interface AppServices {
    val extractor: MediaExtractor
    val transfers: TransferManager
    val library: LibraryRepository
    val blobs: BlobRepository
    val publications: PublicationStore
    val accounts: AccountRepository
    val settings: SettingsRepository
    val storage: StorageRepository
    val publisher: PublicationManager
    val blossom: BlossomManager
    val login: LoginService
    val engine: EngineManager
}
