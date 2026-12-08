package at.example.einkauf.testing

import at.example.einkauf.core.ItemChange
import at.example.einkauf.core.ItemStatus
import at.example.einkauf.data.sync.CachedItem
import at.example.einkauf.data.sync.CachedProduct
import at.example.einkauf.data.sync.CursorStore
import at.example.einkauf.data.sync.ItemCache
import at.example.einkauf.data.sync.ItemChangeStore
import at.example.einkauf.data.sync.PendingScan
import at.example.einkauf.data.sync.PendingScanStore
import at.example.einkauf.data.sync.ProductCache
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** In-memory versions of the Room stores for JVM tests. */
class FakeScanStore : PendingScanStore {
    val scans = MutableStateFlow<List<PendingScan>>(emptyList())
    override suspend fun add(scan: PendingScan) { scans.value = scans.value + scan }
    override suspend fun all() = scans.value.sortedBy { it.scannedAt }
    override suspend fun remove(clientEventIds: Collection<String>) { scans.value = scans.value.filterNot { it.clientEventId in clientEventIds } }
    override suspend fun removeIfPending(clientEventId: String): Boolean {
        val before = scans.value.size
        remove(listOf(clientEventId))
        return scans.value.size < before
    }
    override fun count(): Flow<Int> = scans.map { it.size }
}

class FakeChangeStore : ItemChangeStore {
    val changes = mutableListOf<ItemChange>()
    override suspend fun add(change: ItemChange) { changes += change }
    override suspend fun all() = changes.toList()
    override suspend fun removeForItem(itemId: String) { changes.removeAll { it.itemId == itemId } }
}

class FakeItemCache : ItemCache {
    val items = MutableStateFlow<Map<String, CachedItem>>(emptyMap())
    override fun observe(listId: String): Flow<List<CachedItem>> = items.map { m -> m.values.filter { it.listId == listId } }
    override suspend fun get(itemId: String) = items.value[itemId]
    override suspend fun upsert(items: List<CachedItem>) { this.items.value = this.items.value + items.associateBy { it.id } }
    override suspend fun delete(ids: Collection<String>) { items.value = items.value - ids.toSet() }
    override suspend fun replaceList(listId: String, items: List<CachedItem>) {
        this.items.value = this.items.value.filterValues { it.listId != listId } + items.associateBy { it.id }
    }
    override fun openCount(): Flow<Int> = items.map { m -> m.values.count { it.status == ItemStatus.OPEN } }
}

class FakeProductCache : ProductCache {
    val products = mutableMapOf<String, CachedProduct>()
    override suspend fun get(ean: String) = products[ean]
    override suspend fun upsert(product: CachedProduct) { products[product.ean] = product }
}

class FakeCursorStore : CursorStore {
    val cursors = mutableMapOf<String, String?>()
    override suspend fun get(listId: String) = cursors[listId]
    override suspend fun set(listId: String, cursor: String?) { cursors[listId] = cursor }
}
