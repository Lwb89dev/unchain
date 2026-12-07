package app.unchain.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey

/** The whole task as JSON: the queue is always read and written as a unit. */
@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val json: String,
)

@Entity(tableName = "media", indices = [Index("sha256"), Index("acquiredAt")])
data class MediaEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val title: String,
    val originalTitle: String,
    val description: String?,
    val author: String?,
    val platform: String?,
    val sourceUrl: String?,
    val originalId: String?,
    val license: String?,
    val originalMetadata: String?,
    val publishedAt: Long?,
    val acquiredAt: Long,
    val durationSeconds: Double?,
    val width: Int?,
    val height: Int?,
    val size: Long,
    val mime: String,
    val sha256: String,
    val location: String,
    val fileName: String,
    val thumbnailPath: String?,
    val blurhash: String?,
    val favorite: Boolean,
    /** Newline-separated, with a leading and trailing newline so that a tag can be matched exactly. */
    val tags: String,
    val positionMillis: Long,
)

@Fts4(contentEntity = MediaEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "media_fts")
data class MediaFtsEntity(
    val title: String,
    val originalTitle: String,
    val description: String?,
    val author: String?,
    val platform: String?,
    val tags: String,
)

@Entity(tableName = "collections")
data class CollectionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
)

@Entity(
    tableName = "collection_items",
    primaryKeys = ["collectionId", "mediaId"],
    indices = [Index("mediaId")],
    foreignKeys = [
        ForeignKey(CollectionEntity::class, ["id"], ["collectionId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(MediaEntity::class, ["id"], ["mediaId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class CollectionItemEntity(val collectionId: Long, val mediaId: Long)

@Entity(tableName = "blobs", primaryKeys = ["sha256", "server", "ownerPubkey"])
data class BlobEntity(
    val sha256: String,
    val server: String,
    val url: String,
    val size: Long,
    val mime: String,
    val uploadedAt: Long,
    val ownerPubkey: String,
    val verifiedAt: Long?,
    val fileName: String?,
    val thumbnailUrl: String?,
)

@Entity(tableName = "publications", indices = [Index("sha256"), Index("eventId", unique = true)])
data class PublicationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sha256: String,
    val eventId: String,
    val kind: Int,
    val pubkey: String,
    val createdAt: Long,
    val eventJson: String,
    val accepted: String,
    val rejected: String,
)

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val pubkey: String,
    val signerType: String,
    val signerPackage: String?,
    val bunkerPubkey: String?,
    val bunkerRelays: String,
    val name: String?,
    val picture: String?,
    val nip05: String?,
    val nip05Verified: Boolean,
    val addedAt: Long,
)

/** Blossom servers of an identity, in order of preference. Owner "" is guest mode. */
@Entity(tableName = "servers", primaryKeys = ["owner", "url"])
data class ServerEntity(val owner: String, val url: String, val position: Int)

@Entity(tableName = "relays", primaryKeys = ["owner", "url"])
data class RelayEntity(
    val owner: String,
    val url: String,
    @ColumnInfo(name = "can_read") val read: Boolean,
    @ColumnInfo(name = "can_write") val write: Boolean,
    val position: Int,
)
