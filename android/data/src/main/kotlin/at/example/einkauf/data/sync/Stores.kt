package at.example.einkauf.data.sync

import at.example.einkauf.core.Category
import at.example.einkauf.core.ItemChange
import at.example.einkauf.core.ItemStatus
import kotlinx.coroutines.flow.Flow

/** A scan waiting to be sent (`pending_scans`, SPEC §7 Offline). */
data class PendingScan(
    val clientEventId: String,
    val ean: String,
    val mode: String,
    val quantity: Int,
    val scannedAt: String,
    val listId: String?,
)

/** Cached list item (`cached_items`). */
data class CachedItem(
    val id: String,
    val listId: String,
    val ean: String?,
    val name: String,
    val quantity: Int,
    val category: Category,
    val status: ItemStatus,
    val checkedAt: String?,
    val version: Int,
    val needsName: Boolean,
    val addedByUserId: String?,
)

/** Cached product (`cached_products`), used for offline banner names. */
data class CachedProduct(
    val ean: String,
    val name: String,
    val category: Category,
    val needsName: Boolean,
    val isInstore: Boolean,
)

interface PendingScanStore {
    suspend fun add(scan: PendingScan)
    suspend fun all(): List<PendingScan>
    suspend fun remove(clientEventIds: Collection<String>)
    /** Removes a not yet sent scan (undo while offline). Returns true when it was still pending. */
    suspend fun removeIfPending(clientEventId: String): Boolean
    fun count(): Flow<Int>
}

interface ItemChangeStore {
    suspend fun add(change: ItemChange)
    suspend fun all(): List<ItemChange>
    suspend fun removeForItem(itemId: String)
}

interface ItemCache {
    fun observe(listId: String): Flow<List<CachedItem>>
    suspend fun get(itemId: String): CachedItem?
    suspend fun upsert(items: List<CachedItem>)
    suspend fun delete(ids: Collection<String>)
    suspend fun replaceList(listId: String, items: List<CachedItem>)
    fun openCount(): Flow<Int>
}

interface ProductCache {
    suspend fun get(ean: String): CachedProduct?
    suspend fun upsert(product: CachedProduct)
}

/** Delta-sync cursors per list. */
interface CursorStore {
    suspend fun get(listId: String): String?
    suspend fun set(listId: String, cursor: String?)
}
