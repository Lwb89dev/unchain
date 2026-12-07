package app.unchain.core.database

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY id")
    fun observe(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks ORDER BY id")
    suspend fun all(): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun get(id: Long): TaskEntity?

    @Insert
    suspend fun insert(task: TaskEntity): Long

    @Update
    suspend fun update(task: TaskEntity)

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface MediaDao {
    @RawQuery(observedEntities = [MediaEntity::class, MediaFtsEntity::class, BlobEntity::class, CollectionItemEntity::class])
    fun observe(query: SupportSQLiteQuery): Flow<List<MediaEntity>>

    @Query("SELECT * FROM media WHERE id = :id")
    fun observeItem(id: Long): Flow<MediaEntity?>

    @Query("SELECT DISTINCT platform FROM media WHERE platform IS NOT NULL ORDER BY platform COLLATE NOCASE")
    fun observePlatforms(): Flow<List<String>>

    @Query("SELECT tags FROM media")
    fun observeTags(): Flow<List<String>>

    @Query("SELECT * FROM media WHERE id = :id")
    suspend fun get(id: Long): MediaEntity?

    @Query("SELECT * FROM media WHERE sha256 = :sha256 LIMIT 1")
    suspend fun findByHash(sha256: String): MediaEntity?

    @Query("SELECT * FROM media ORDER BY acquiredAt DESC")
    suspend fun all(): List<MediaEntity>

    @Insert
    suspend fun insert(media: MediaEntity): Long

    @Update
    suspend fun update(media: MediaEntity)

    @Query("UPDATE media SET positionMillis = :position WHERE id = :id")
    suspend fun savePosition(id: Long, position: Long)

    @Query("DELETE FROM media WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(
        "SELECT c.id AS id, c.name AS name, COUNT(i.mediaId) AS itemCount FROM collections c " +
            "LEFT JOIN collection_items i ON i.collectionId = c.id GROUP BY c.id ORDER BY c.name COLLATE NOCASE",
    )
    fun observeCollections(): Flow<List<CollectionRow>>

    @Query("SELECT collectionId FROM collection_items WHERE mediaId = :mediaId")
    fun observeCollectionsOf(mediaId: Long): Flow<List<Long>>

    @Insert
    suspend fun insertCollection(collection: CollectionEntity): Long

    @Query("DELETE FROM collections WHERE id = :id")
    suspend fun deleteCollection(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addToCollection(item: CollectionItemEntity)

    @Query("DELETE FROM collection_items WHERE collectionId = :collectionId AND mediaId = :mediaId")
    suspend fun removeFromCollection(collectionId: Long, mediaId: Long)
}

data class CollectionRow(val id: Long, val name: String, val itemCount: Int)

@Dao
interface BlobDao {
    @Query("SELECT * FROM blobs ORDER BY uploadedAt DESC")
    fun observeAll(): Flow<List<BlobEntity>>

    @Query("SELECT * FROM blobs WHERE sha256 = :sha256")
    suspend fun copies(sha256: String): List<BlobEntity>

    @Upsert
    suspend fun save(blob: BlobEntity)

    @Query("DELETE FROM blobs WHERE sha256 = :sha256 AND server = :server AND ownerPubkey = :owner")
    suspend fun delete(sha256: String, server: String, owner: String)

    @Query("DELETE FROM blobs WHERE ownerPubkey = :owner")
    suspend fun deleteOwner(owner: String)
}

@Dao
interface PublicationDao {
    @Query("SELECT * FROM publications WHERE sha256 = :sha256 ORDER BY createdAt DESC")
    fun observe(sha256: String): Flow<List<PublicationEntity>>

    /** Publishing the same event again just updates which relays have it. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(publication: PublicationEntity): Long
}

@Dao
abstract class AccountDao {
    @Query("SELECT * FROM accounts ORDER BY addedAt")
    abstract suspend fun accounts(): List<AccountEntity>

    @Upsert
    abstract suspend fun save(account: AccountEntity)

    @Query("DELETE FROM accounts WHERE pubkey = :pubkey")
    abstract suspend fun deleteAccount(pubkey: String)

    @Query("SELECT url FROM servers WHERE owner = :owner ORDER BY position")
    abstract fun observeServers(owner: String): Flow<List<String>>

    @Query("SELECT url FROM servers WHERE owner = :owner ORDER BY position")
    abstract suspend fun servers(owner: String): List<String>

    @Query("DELETE FROM servers WHERE owner = :owner")
    abstract suspend fun deleteServers(owner: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertServers(servers: List<ServerEntity>)

    @Transaction
    open suspend fun replaceServers(owner: String, urls: List<String>) {
        deleteServers(owner)
        insertServers(urls.mapIndexed { index, url -> ServerEntity(owner, url, index) })
    }

    @Query("SELECT * FROM relays WHERE owner = :owner ORDER BY position")
    abstract fun observeRelays(owner: String): Flow<List<RelayEntity>>

    @Query("SELECT * FROM relays WHERE owner = :owner ORDER BY position")
    abstract suspend fun relays(owner: String): List<RelayEntity>

    @Query("DELETE FROM relays WHERE owner = :owner")
    abstract suspend fun deleteRelays(owner: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertRelays(relays: List<RelayEntity>)

    @Transaction
    open suspend fun replaceRelays(owner: String, relays: List<RelayEntity>) {
        deleteRelays(owner)
        insertRelays(relays)
    }
}

@Database(
    entities = [
        TaskEntity::class, MediaEntity::class, MediaFtsEntity::class, CollectionEntity::class,
        CollectionItemEntity::class, BlobEntity::class, PublicationEntity::class, AccountEntity::class,
        ServerEntity::class, RelayEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class UnchainDatabase : RoomDatabase() {
    abstract fun tasks(): TaskDao
    abstract fun media(): MediaDao
    abstract fun blobs(): BlobDao
    abstract fun publications(): PublicationDao
    abstract fun accounts(): AccountDao
}
