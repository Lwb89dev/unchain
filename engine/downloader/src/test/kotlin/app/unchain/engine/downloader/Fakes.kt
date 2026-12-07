package app.unchain.engine.downloader

import app.unchain.core.model.Account
import app.unchain.core.model.AccountRepository
import app.unchain.core.model.AppSettings
import app.unchain.core.model.AudioStream
import app.unchain.core.model.BlobCopy
import app.unchain.core.model.BlobRepository
import app.unchain.core.model.LibraryQuery
import app.unchain.core.model.LibraryRepository
import app.unchain.core.model.MediaCollection
import app.unchain.core.model.MediaItem
import app.unchain.core.model.ProbeResult
import app.unchain.core.model.ProcessingPlan
import app.unchain.core.model.SettingsRepository
import app.unchain.core.model.StorageRepository
import app.unchain.core.model.StoredFile
import app.unchain.core.model.TaskStore
import app.unchain.core.model.ThumbnailResult
import app.unchain.core.model.TranscodingEngine
import app.unchain.core.model.TransferTask
import app.unchain.core.model.VideoStream
import app.unchain.protocol.blossom.BlobSource
import app.unchain.protocol.blossom.FileBlobSource
import app.unchain.protocol.nostr.RelayEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.io.File

class MemoryTaskStore : TaskStore {
    private val rows = MutableStateFlow<Map<Long, TransferTask>>(emptyMap())
    private var next = 1L

    override fun observe(): Flow<List<TransferTask>> = rows.map { it.values.toList() }
    override suspend fun all() = rows.value.values.toList()
    override suspend fun get(id: Long) = rows.value[id]

    override suspend fun insert(task: TransferTask): Long = synchronized(this) {
        val id = next++
        rows.value = rows.value + (id to task.copy(id = id))
        id
    }

    override suspend fun update(id: Long, change: (TransferTask) -> TransferTask): TransferTask? = synchronized(this) {
        val current = rows.value[id] ?: return null
        val updated = change(current)
        rows.value = rows.value + (id to updated)
        updated
    }

    override suspend fun delete(id: Long) = synchronized(this) { rows.value = rows.value - id }
}

class MemoryLibrary : LibraryRepository {
    val items = mutableListOf<MediaItem>()
    override suspend fun get(id: Long) = items.firstOrNull { it.id == id }
    override suspend fun findByHash(sha256: String) = items.firstOrNull { it.sha256 == sha256 }
    override suspend fun add(item: MediaItem): Long {
        val id = items.size + 1L
        items.add(item.copy(id = id))
        return id
    }
    override suspend fun update(item: MediaItem) = Unit
    override suspend fun savePosition(id: Long, positionMillis: Long) = Unit
    override suspend fun remove(id: Long) {
        items.removeIf { it.id == id }
    }
    override fun observe(query: LibraryQuery) = MutableStateFlow(items.toList())
    override fun observeItem(id: Long) = MutableStateFlow(items.firstOrNull { it.id == id })
    override fun observePlatforms() = MutableStateFlow(emptyList<String>())
    override fun observeTags() = MutableStateFlow(emptyList<String>())
    override suspend fun exportCatalog() = "[]"
    override fun observeCollections() = MutableStateFlow(emptyList<MediaCollection>())
    override fun observeCollectionsOf(mediaId: Long) = MutableStateFlow(emptyList<Long>())
    override suspend fun createCollection(name: String) = 1L
    override suspend fun deleteCollection(id: Long) = Unit
    override suspend fun setInCollection(collectionId: Long, mediaId: Long, member: Boolean) = Unit
}

class MemoryBlobs : BlobRepository {
    val copies = mutableListOf<BlobCopy>()
    override fun observeAll() = MutableStateFlow(copies.toList())
    override suspend fun copies(sha256: String) = copies.filter { it.sha256 == sha256 }
    override suspend fun save(copy: BlobCopy) {
        copies.removeIf { it.sha256 == copy.sha256 && it.server == copy.server }
        copies.add(copy)
    }
    override suspend fun remove(sha256: String, server: String, ownerPubkey: String) {
        copies.removeIf { it.sha256 == sha256 && it.server == server }
    }
}

class MemoryAccounts : AccountRepository {
    override val accounts = MutableStateFlow<List<Account>>(emptyList())
    override val active = MutableStateFlow<Account?>(null)
    var serverList = emptyList<String>()

    override suspend fun setActive(pubkey: String?) {
        active.value = accounts.value.firstOrNull { it.pubkey == pubkey }
    }
    override suspend fun save(account: Account) {
        accounts.value = accounts.value + account
    }
    override suspend fun remove(pubkey: String) {
        accounts.value = accounts.value.filterNot { it.pubkey == pubkey }
        if (active.value?.pubkey == pubkey) active.value = null
    }
    override fun observeServers(owner: String) = MutableStateFlow(serverList)
    override suspend fun servers(owner: String) = serverList
    override suspend fun setServers(owner: String, servers: List<String>) {
        serverList = servers
    }
    override fun observeRelays(owner: String) = MutableStateFlow(emptyList<RelayEntry>())
    override suspend fun relays(owner: String) = emptyList<RelayEntry>()
    override suspend fun setRelays(owner: String, relays: List<RelayEntry>) = Unit
}

class MemorySettings(initial: AppSettings = AppSettings()) : SettingsRepository {
    override val settings = MutableStateFlow(initial)
    override suspend fun update(change: (AppSettings) -> AppSettings) {
        settings.value = change(settings.value)
    }
}

class TempStorage(private val root: File) : StorageRepository {
    private val exported = File(root, "exported").apply { mkdirs() }
    var free = Long.MAX_VALUE / 2

    override fun workDir(taskId: Long) = File(root, "work/$taskId").apply { mkdirs() }
    override fun clearWorkDir(taskId: Long) {
        File(root, "work/$taskId").deleteRecursively()
    }
    override fun thumbnailFile(sha256: String) = File(root, "$sha256.jpg")
    override fun subtitleDir(sha256: String) = File(root, "subtitles/$sha256")
    override suspend fun export(file: File, fileName: String, mime: String): StoredFile {
        val target = File(exported, fileName)
        file.copyTo(target, overwrite = true)
        return StoredFile(target.absolutePath, fileName)
    }
    override fun source(location: String): BlobSource? = File(location).takeIf { it.isFile }?.let(::FileBlobSource)
    override suspend fun delete(location: String) = File(location).delete()
    override fun freeSpace() = free
    override fun workSize() = 0L
}

/** Pretends every file is an already compatible H.264/AAC MP4. */
class PassThroughTranscoder : TranscodingEngine {
    var processed = 0
    override suspend fun probe(file: File) = ProbeResult(
        format = "mov,mp4,m4a",
        durationSeconds = 2.0,
        size = file.length(),
        video = VideoStream("h264", 640, 360, "yuv420p"),
        audio = AudioStream("aac"),
    )

    override suspend fun process(input: File, plan: ProcessingPlan, workDir: File, onProgress: (Float) -> Unit): File {
        processed++
        return File(workDir, "processed.${plan.extension}").also { input.copyTo(it, overwrite = true) }
    }

    override suspend fun thumbnail(file: File, output: File): ThumbnailResult? = null
}
