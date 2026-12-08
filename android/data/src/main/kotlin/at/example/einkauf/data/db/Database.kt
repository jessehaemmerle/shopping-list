package at.example.einkauf.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Local tables of SPEC §7 Offline. Names match the spec. */
@Entity(tableName = "pending_scans")
data class PendingScanEntity(
    @PrimaryKey val clientEventId: String,
    val ean: String,
    val mode: String,
    val quantity: Int,
    val scannedAt: String,
    val listId: String?,
)

@Entity(tableName = "pending_item_changes", indices = [Index("itemId")])
data class PendingItemChangeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val itemId: String,
    val baseVersion: Int,
    val status: String?,
    val quantity: Int?,
    val name: String?,
    val changedAtMillis: Long,
)

@Entity(tableName = "cached_items", indices = [Index("listId")])
data class CachedItemEntity(
    @PrimaryKey val id: String,
    val listId: String,
    val ean: String?,
    val name: String,
    val quantity: Int,
    val category: String,
    val status: String,
    val checkedAt: String?,
    val version: Int,
    val needsName: Boolean,
    val addedByUserId: String?,
)

@Entity(tableName = "cached_products")
data class CachedProductEntity(
    @PrimaryKey val ean: String,
    val name: String,
    val category: String,
    val needsName: Boolean,
    val isInstore: Boolean,
)

@Dao
interface PendingScanDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(scan: PendingScanEntity)

    // Insertion order is scan order (scannedAt strings do not sort reliably within a second).
    @Query("SELECT * FROM pending_scans ORDER BY rowid")
    suspend fun all(): List<PendingScanEntity>

    @Query("DELETE FROM pending_scans WHERE clientEventId IN (:ids)")
    suspend fun delete(ids: List<String>): Int

    @Query("SELECT COUNT(*) FROM pending_scans")
    fun count(): Flow<Int>
}

@Dao
interface PendingItemChangeDao {
    @Insert
    suspend fun insert(change: PendingItemChangeEntity)

    @Query("SELECT * FROM pending_item_changes ORDER BY id")
    suspend fun all(): List<PendingItemChangeEntity>

    @Query("DELETE FROM pending_item_changes WHERE itemId = :itemId")
    suspend fun deleteForItem(itemId: String)

    @Query("DELETE FROM pending_item_changes WHERE itemId = :itemId AND id <= :maxId")
    suspend fun deleteUpTo(itemId: String, maxId: Long)

    @Query("UPDATE pending_item_changes SET baseVersion = :version WHERE itemId = :itemId")
    suspend fun rebase(itemId: String, version: Int)
}

@Dao
interface CachedItemDao {
    @Query("SELECT * FROM cached_items WHERE listId = :listId")
    fun observe(listId: String): Flow<List<CachedItemEntity>>

    @Query("SELECT * FROM cached_items WHERE id = :id")
    suspend fun get(id: String): CachedItemEntity?

    @Upsert
    suspend fun upsert(items: List<CachedItemEntity>)

    @Query("DELETE FROM cached_items WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("DELETE FROM cached_items WHERE listId = :listId")
    suspend fun deleteList(listId: String)

    @Query("DELETE FROM cached_items WHERE listId NOT IN (:listIds)")
    suspend fun retainLists(listIds: List<String>)

    @Transaction
    suspend fun replaceList(listId: String, items: List<CachedItemEntity>) {
        deleteList(listId)
        upsert(items)
    }

    @Query("SELECT COUNT(*) FROM cached_items WHERE status = 'open'")
    fun openCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM cached_items WHERE status = 'open'")
    suspend fun openCountNow(): Int

    @Query("DELETE FROM cached_items")
    suspend fun clear()
}

@Dao
interface CachedProductDao {
    @Query("SELECT * FROM cached_products WHERE ean = :ean")
    suspend fun get(ean: String): CachedProductEntity?

    @Upsert
    suspend fun upsert(product: CachedProductEntity)

    @Query("DELETE FROM cached_products")
    suspend fun clear()
}

@Database(
    entities = [PendingScanEntity::class, PendingItemChangeEntity::class, CachedItemEntity::class, CachedProductEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class EinkaufDatabase : RoomDatabase() {
    abstract fun pendingScans(): PendingScanDao
    abstract fun pendingItemChanges(): PendingItemChangeDao
    abstract fun cachedItems(): CachedItemDao
    abstract fun cachedProducts(): CachedProductDao
}
