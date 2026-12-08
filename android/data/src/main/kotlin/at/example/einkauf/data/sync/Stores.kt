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

/** A queued change with its row id (insertion order). */
data class QueuedChange(val id: Long, val change: ItemChange)

interface ItemChangeStore {
    suspend fun add(change: ItemChange)
    suspend fun all(): List<ItemChange>
    suspend fun queued(): List<QueuedChange>
    suspend fun removeForItem(itemId: String)
    /** Removes only the rows a flush has sent; later taps stay queued. */
    suspend fun removeUpTo(itemId: String, maxId: Long)
    /** Moves the remaining rows of an item onto the server version just received. */
    suspend fun rebase(itemId: String, version: Int)
}

interface ItemCache {
    fun observe(listId: String): Flow<List<CachedItem>>
    suspend fun get(itemId: String): CachedItem?
    suspend fun upsert(items: List<CachedItem>)
    suspend fun delete(ids: Collection<String>)
    suspend fun replaceList(listId: String, items: List<CachedItem>)
    /** Drops items of lists that no longer exist. */
    suspend fun retainLists(listIds: Set<String>)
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

/**
 * Writes server state into the cache and re-applies changes that are still
 * queued for those items, so a live event or a sync answer never reverts a
 * tap the server has not seen yet (optimistic UI, SPEC §5.4).
 */
suspend fun ItemCache.upsertKeepingLocal(fresh: List<CachedItem>, changes: ItemChangeStore) {
    if (fresh.isEmpty()) return
    upsert(fresh)
    reapplyQueued(fresh.map { it.id }.toSet(), changes)
}

suspend fun ItemCache.reapplyQueued(itemIds: Set<String>?, changes: ItemChangeStore) {
    val pending = changes.all().filter { itemIds == null || it.itemId in itemIds }
    for (change in at.example.einkauf.core.ItemSync.coalesce(pending)) {
        val cached = get(change.itemId) ?: continue
        val applied = at.example.einkauf.core.ItemSync.applyLocally(cached.toState(), change)
        upsert(listOf(cached.copy(status = applied.status, quantity = applied.quantity, name = applied.name)))
    }
}
