package app.unchain.core.database

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import app.unchain.core.model.Account
import app.unchain.core.model.AccountRepository
import app.unchain.core.model.BlobCopy
import app.unchain.core.model.BlobRepository
import app.unchain.core.model.LibraryQuery
import app.unchain.core.model.LibraryRepository
import app.unchain.core.model.LibrarySort
import app.unchain.core.model.MediaCollection
import app.unchain.core.model.MediaItem
import app.unchain.core.model.MediaKind
import app.unchain.core.model.PublicationRecord
import app.unchain.core.model.PublicationStore
import app.unchain.core.model.SignerType
import app.unchain.core.model.TaskStore
import app.unchain.core.model.TransferTask
import app.unchain.core.model.UploadFilter
import app.unchain.protocol.nostr.RelayEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

private val storageJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

private fun List<String>.joined() = joinToString("\n")
private fun String.split() = split('\n').filter { it.isNotEmpty() }

fun openDatabase(context: Context, name: String = "unchain.db"): UnchainDatabase =
    Room.databaseBuilder(context.applicationContext, UnchainDatabase::class.java, name).build()

class RoomTaskStore(private val database: UnchainDatabase) : TaskStore {
    private val dao = database.tasks()

    private fun TaskEntity.toModel(): TransferTask? =
        runCatching { storageJson.decodeFromString(TransferTask.serializer(), json).copy(id = id) }.getOrNull()

    private fun TransferTask.encode() = storageJson.encodeToString(TransferTask.serializer(), this)

    override fun observe(): Flow<List<TransferTask>> = dao.observe().map { rows -> rows.mapNotNull { it.toModel() } }
    override suspend fun all() = dao.all().mapNotNull { it.toModel() }
    override suspend fun get(id: Long) = dao.get(id)?.toModel()
    override suspend fun insert(task: TransferTask): Long = dao.insert(TaskEntity(0, task.encode()))

    override suspend fun update(id: Long, change: (TransferTask) -> TransferTask): TransferTask? = database.withTransaction {
        val current = dao.get(id)?.toModel() ?: return@withTransaction null
        val updated = change(current).copy(id = id)
        dao.update(TaskEntity(id, updated.encode()))
        updated
    }

    override suspend fun delete(id: Long) = dao.delete(id)
}

private fun MediaEntity.toModel() = MediaItem(
    id = id,
    kind = if (kind == MediaKind.AUDIO.name) MediaKind.AUDIO else MediaKind.VIDEO,
    title = title,
    originalTitle = originalTitle,
    description = description,
    author = author,
    platform = platform,
    sourceUrl = sourceUrl,
    originalId = originalId,
    license = license,
    originalMetadata = originalMetadata,
    publishedAt = publishedAt,
    acquiredAt = acquiredAt,
    durationSeconds = durationSeconds,
    width = width,
    height = height,
    size = size,
    mime = mime,
    sha256 = sha256,
    location = location,
    fileName = fileName,
    thumbnailPath = thumbnailPath,
    blurhash = blurhash,
    favorite = favorite,
    tags = tags.split(),
    positionMillis = positionMillis,
)

private fun MediaItem.toEntity() = MediaEntity(
    id = id,
    kind = kind.name,
    title = title,
    originalTitle = originalTitle,
    description = description,
    author = author,
    platform = platform,
    sourceUrl = sourceUrl,
    originalId = originalId,
    license = license,
    originalMetadata = originalMetadata,
    publishedAt = publishedAt,
    acquiredAt = acquiredAt,
    durationSeconds = durationSeconds,
    width = width,
    height = height,
    size = size,
    mime = mime,
    sha256 = sha256,
    location = location,
    fileName = fileName,
    thumbnailPath = thumbnailPath,
    blurhash = blurhash,
    favorite = favorite,
    tags = tags.map { it.replace('\n', ' ').trim() }.filter { it.isNotEmpty() }.distinct()
        .let { if (it.isEmpty()) "" else it.joinToString("\n", "\n", "\n") },
    positionMillis = positionMillis,
)

/** Builds the library query. User input only ever travels as bound parameters. */
internal object LibrarySql {
    fun build(query: LibraryQuery): Pair<String, List<Any>> {
        val where = mutableListOf<String>()
        val args = mutableListOf<Any>()

        val text = query.text.trim()
        if (text.isNotEmpty()) {
            val terms = text.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.take(10)
            val like = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            // Prefix search on words, plus a substring match for scripts without word breaks.
            val substring = "title LIKE ? ESCAPE '\\'"
            if (terms.isEmpty()) {
                where.add(substring)
                args.add(like)
            } else {
                where.add("(id IN (SELECT docid FROM media_fts WHERE media_fts MATCH ?) OR $substring)")
                args.add(terms.joinToString(" ") { "${it.lowercase()}*" })
                args.add(like)
            }
        }
        query.kind?.let {
            where.add("kind = ?")
            args.add(it.name)
        }
        if (query.favoritesOnly) where.add("favorite = 1")
        query.platform?.let {
            where.add("platform = ?")
            args.add(it)
        }
        query.collectionId?.let {
            where.add("id IN (SELECT mediaId FROM collection_items WHERE collectionId = ?)")
            args.add(it)
        }
        query.tag?.let {
            where.add("instr(tags, ?) > 0")
            args.add("\n$it\n")
        }
        when (query.upload) {
            UploadFilter.ANY -> Unit
            UploadFilter.UPLOADED -> where.add("EXISTS (SELECT 1 FROM blobs WHERE blobs.sha256 = media.sha256)")
            UploadFilter.NOT_UPLOADED -> where.add("NOT EXISTS (SELECT 1 FROM blobs WHERE blobs.sha256 = media.sha256)")
        }
        val order = when (query.sort) {
            LibrarySort.NEWEST -> "acquiredAt DESC, id DESC"
            LibrarySort.OLDEST -> "acquiredAt ASC, id ASC"
            LibrarySort.LARGEST -> "size DESC"
            LibrarySort.LONGEST -> "durationSeconds DESC"
            LibrarySort.TITLE -> "title COLLATE NOCASE ASC"
        }
        val clause = if (where.isEmpty()) "" else where.joinToString(" AND ", " WHERE ")
        return "SELECT * FROM media$clause ORDER BY $order" to args
    }
}

class RoomLibraryRepository(database: UnchainDatabase) : LibraryRepository {
    private val dao = database.media()

    override fun observe(query: LibraryQuery): Flow<List<MediaItem>> {
        val (sql, args) = LibrarySql.build(query)
        return dao.observe(SimpleSQLiteQuery(sql, args.toTypedArray())).map { rows -> rows.map { it.toModel() } }
    }

    override fun observeItem(id: Long) = dao.observeItem(id).map { it?.toModel() }
    override fun observePlatforms() = dao.observePlatforms()
    override fun observeTags() = dao.observeTags().map { rows -> rows.flatMap { it.split() }.distinct().sorted() }
    override suspend fun get(id: Long) = dao.get(id)?.toModel()
    override suspend fun findByHash(sha256: String) = dao.findByHash(sha256)?.toModel()
    override suspend fun add(item: MediaItem) = dao.insert(item.toEntity())
    override suspend fun update(item: MediaItem) = dao.update(item.toEntity())
    override suspend fun savePosition(id: Long, positionMillis: Long) = dao.savePosition(id, positionMillis)
    override suspend fun remove(id: Long) = dao.delete(id)

    override suspend fun exportCatalog(): String {
        val items = dao.all().map { it.toModel() }
        val catalog = buildJsonObject {
            put("format", "unchain-catalog")
            put("version", 1)
            putJsonArray("items") {
                items.forEach { item ->
                    addJsonObject {
                        put("sha256", item.sha256)
                        put("title", item.title)
                        put("originalTitle", item.originalTitle)
                        put("kind", item.kind.name.lowercase())
                        put("mime", item.mime)
                        put("size", item.size)
                        put("fileName", item.fileName)
                        item.author?.let { put("originalAuthor", it) }
                        item.platform?.let { put("platform", it) }
                        item.sourceUrl?.let { put("sourceUrl", it) }
                        item.originalId?.let { put("originalId", it) }
                        item.license?.let { put("license", it) }
                        item.description?.let { put("description", it) }
                        item.publishedAt?.let { put("publishedAt", it) }
                        put("acquiredAt", item.acquiredAt)
                        item.durationSeconds?.let { put("durationSeconds", it) }
                        item.width?.let { put("width", it) }
                        item.height?.let { put("height", it) }
                        putJsonArray("tags") { item.tags.forEach { add(it) } }
                    }
                }
            }
        }
        return Json { prettyPrint = true }.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), catalog)
    }

    override fun observeCollections() =
        dao.observeCollections().map { rows -> rows.map { MediaCollection(it.id, it.name, it.itemCount) } }

    override fun observeCollectionsOf(mediaId: Long) = dao.observeCollectionsOf(mediaId)
    override suspend fun createCollection(name: String) = dao.insertCollection(CollectionEntity(0, name.trim().take(80)))
    override suspend fun deleteCollection(id: Long) = dao.deleteCollection(id)

    override suspend fun setInCollection(collectionId: Long, mediaId: Long, member: Boolean) {
        if (member) {
            dao.addToCollection(CollectionItemEntity(collectionId, mediaId))
        } else {
            dao.removeFromCollection(collectionId, mediaId)
        }
    }
}

class RoomBlobRepository(database: UnchainDatabase) : BlobRepository {
    private val dao = database.blobs()

    private fun BlobEntity.toModel() =
        BlobCopy(sha256, server, url, size, mime, uploadedAt, ownerPubkey, verifiedAt, fileName, thumbnailUrl)

    override fun observeAll() = dao.observeAll().map { rows -> rows.map { it.toModel() } }
    override suspend fun copies(sha256: String) = dao.copies(sha256).map { it.toModel() }
    override suspend fun save(copy: BlobCopy) {
        // A listing does not know our local name or thumbnail: keep what we had.
        val known = dao.copies(copy.sha256).firstOrNull { it.server == copy.server && it.ownerPubkey == copy.ownerPubkey }
        dao.save(
            BlobEntity(
                copy.sha256, copy.server, copy.url, copy.size, copy.mime, copy.uploadedAt, copy.ownerPubkey,
                copy.verifiedAt ?: known?.verifiedAt, copy.fileName ?: known?.fileName, copy.thumbnailUrl ?: known?.thumbnailUrl,
            ),
        )
    }
    override suspend fun remove(sha256: String, server: String, ownerPubkey: String) = dao.delete(sha256, server, ownerPubkey)
}

class RoomPublicationStore(database: UnchainDatabase) : PublicationStore {
    private val dao = database.publications()

    override fun observe(sha256: String) = dao.observe(sha256).map { rows ->
        rows.map {
            PublicationRecord(it.id, it.sha256, it.eventId, it.kind, it.pubkey, it.createdAt, it.eventJson, it.accepted.split(), it.rejected.split())
        }
    }

    override suspend fun save(record: PublicationRecord) = dao.save(
        PublicationEntity(
            record.id, record.sha256, record.eventId, record.kind, record.pubkey, record.createdAt, record.eventJson,
            record.accepted.joined(), record.rejected.joined(),
        ),
    )
}

/** Where the identity currently selected is remembered. */
interface ActiveAccountStore {
    suspend fun read(): String?
    suspend fun write(pubkey: String?)
}

class RoomAccountRepository(
    private val database: UnchainDatabase,
    private val activeStore: ActiveAccountStore,
    /** Deletes everything secret about an identity. */
    private val onRemove: suspend (Account) -> Unit,
) : AccountRepository {
    private val dao = database.accounts()
    private val lock = Mutex()
    private val all = MutableStateFlow<List<Account>>(emptyList())
    private val current = MutableStateFlow<Account?>(null)

    override val accounts: StateFlow<List<Account>> = all.asStateFlow()
    override val active: StateFlow<Account?> = current.asStateFlow()

    /** Must complete before anything asks who is logged in. */
    suspend fun load() = lock.withLock { refresh(activeStore.read()) }

    private suspend fun refresh(activePubkey: String?) {
        all.value = dao.accounts().map { it.toModel() }
        current.value = all.value.firstOrNull { it.pubkey == activePubkey }
    }

    private fun AccountEntity.toModel() = Account(
        pubkey = pubkey,
        signerType = SignerType.valueOf(signerType),
        signerPackage = signerPackage,
        bunkerPubkey = bunkerPubkey,
        bunkerRelays = bunkerRelays.split(),
        name = name,
        picture = picture,
        nip05 = nip05,
        nip05Verified = nip05Verified,
        addedAt = addedAt,
    )

    override suspend fun setActive(pubkey: String?) = lock.withLock {
        activeStore.write(pubkey)
        refresh(pubkey)
    }

    override suspend fun save(account: Account) = lock.withLock {
        dao.save(
            AccountEntity(
                account.pubkey, account.signerType.name, account.signerPackage, account.bunkerPubkey,
                account.bunkerRelays.joined(), account.name, account.picture, account.nip05, account.nip05Verified, account.addedAt,
            ),
        )
        refresh(current.value?.pubkey)
    }

    override suspend fun remove(pubkey: String) = lock.withLock {
        val account = all.value.firstOrNull { it.pubkey == pubkey } ?: return@withLock
        onRemove(account)
        database.withTransaction {
            dao.deleteAccount(pubkey)
            dao.deleteServers(pubkey)
            dao.deleteRelays(pubkey)
            database.blobs().deleteOwner(pubkey)
        }
        val next = current.value?.pubkey?.takeIf { it != pubkey }
        activeStore.write(next)
        refresh(next)
    }

    override fun observeServers(owner: String) = dao.observeServers(owner)
    override suspend fun servers(owner: String) = dao.servers(owner)
    override suspend fun setServers(owner: String, servers: List<String>) = dao.replaceServers(owner, servers.distinct())

    private fun RelayEntity.toModel() = RelayEntry(url, read, write)

    override fun observeRelays(owner: String) = dao.observeRelays(owner).map { rows -> rows.map { it.toModel() } }
    override suspend fun relays(owner: String) = dao.relays(owner).map { it.toModel() }
    override suspend fun setRelays(owner: String, relays: List<RelayEntry>) = dao.replaceRelays(
        owner,
        relays.distinctBy { it.url }.mapIndexed { index, relay -> RelayEntity(owner, relay.url, relay.read, relay.write, index) },
    )
}
