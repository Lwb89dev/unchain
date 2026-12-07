package app.unchain.core.model

import app.unchain.protocol.blossom.BlobSource
import app.unchain.protocol.nostr.RelayEntry
import app.unchain.protocol.nostr.signer.NostrSigner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

interface TaskStore {
    fun observe(): Flow<List<TransferTask>>
    suspend fun all(): List<TransferTask>
    suspend fun get(id: Long): TransferTask?
    suspend fun insert(task: TransferTask): Long

    /** Atomically applies [change] to the stored task; returns null if it no longer exists. */
    suspend fun update(id: Long, change: (TransferTask) -> TransferTask): TransferTask?
    suspend fun delete(id: Long)
}

interface LibraryRepository {
    fun observe(query: LibraryQuery): Flow<List<MediaItem>>
    fun observeItem(id: Long): Flow<MediaItem?>
    fun observePlatforms(): Flow<List<String>>
    fun observeTags(): Flow<List<String>>
    suspend fun get(id: Long): MediaItem?
    suspend fun findByHash(sha256: String): MediaItem?
    suspend fun add(item: MediaItem): Long
    suspend fun update(item: MediaItem)
    suspend fun savePosition(id: Long, positionMillis: Long)
    suspend fun remove(id: Long)
    suspend fun exportCatalog(): String

    fun observeCollections(): Flow<List<MediaCollection>>
    fun observeCollectionsOf(mediaId: Long): Flow<List<Long>>
    suspend fun createCollection(name: String): Long
    suspend fun deleteCollection(id: Long)
    suspend fun setInCollection(collectionId: Long, mediaId: Long, member: Boolean)
}

interface BlobRepository {
    fun observeAll(): Flow<List<BlobCopy>>
    suspend fun copies(sha256: String): List<BlobCopy>
    suspend fun save(copy: BlobCopy)
    suspend fun remove(sha256: String, server: String, ownerPubkey: String)
}

interface PublicationStore {
    fun observe(sha256: String): Flow<List<PublicationRecord>>
    suspend fun save(record: PublicationRecord): Long
}

interface AccountRepository {
    val accounts: StateFlow<List<Account>>
    val active: StateFlow<Account?>

    suspend fun setActive(pubkey: String?)
    suspend fun save(account: Account)

    /** Forgets the account, its secrets, servers and relays. */
    suspend fun remove(pubkey: String)

    /** Ordered: the first server is the primary one. [owner] is empty in guest mode. */
    fun observeServers(owner: String): Flow<List<String>>
    suspend fun servers(owner: String): List<String>
    suspend fun setServers(owner: String, servers: List<String>)

    fun observeRelays(owner: String): Flow<List<RelayEntry>>
    suspend fun relays(owner: String): List<RelayEntry>
    suspend fun setRelays(owner: String, relays: List<RelayEntry>)
}

interface SettingsRepository {
    val settings: StateFlow<AppSettings>
    suspend fun update(change: (AppSettings) -> AppSettings)
}

data class StoredFile(val location: String, val fileName: String)

interface StorageRepository {
    /** Private, per-task working directory. */
    fun workDir(taskId: Long): File
    fun clearWorkDir(taskId: Long)
    fun thumbnailFile(sha256: String): File

    /** Subtitle files that were downloaded next to a video rather than into it. */
    fun subtitleDir(sha256: String): File

    /** Moves a finished file to the place the user chose (MediaStore or a picked folder). */
    suspend fun export(file: File, fileName: String, mime: String): StoredFile

    fun source(location: String): BlobSource?
    suspend fun delete(location: String): Boolean

    /** Free bytes on the volume used for working files. */
    fun freeSpace(): Long
    fun workSize(): Long
}

/** Produces the signer of a specific identity; never "whoever is active now". */
interface SignerProvider {
    suspend fun signer(pubkey: String): NostrSigner
}

/** Keeps the process alive and re-runs the queue under the system's rules. */
interface TransferScheduler {
    fun schedule()
}

interface TransferManager {
    val tasks: Flow<List<TransferTask>>
    val progress: StateFlow<Map<Long, TransferProgress>>

    suspend fun enqueue(requests: List<TransferRequest>): List<Long>
    suspend fun pause(id: Long)
    suspend fun resume(id: Long)
    suspend fun cancel(id: Long)
    suspend fun retry(id: Long)
    suspend fun setPriority(id: Long, priority: Int)
    suspend fun remove(id: Long)
    suspend fun clearFinished()
}
