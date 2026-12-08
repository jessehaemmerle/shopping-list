package at.example.einkauf.data.db

import at.example.einkauf.core.Category
import at.example.einkauf.core.ItemChange
import at.example.einkauf.core.ItemStatus
import at.example.einkauf.data.sync.CachedItem
import at.example.einkauf.data.sync.CachedProduct
import at.example.einkauf.data.sync.ItemCache
import at.example.einkauf.data.sync.ItemChangeStore
import at.example.einkauf.data.sync.PendingScan
import at.example.einkauf.data.sync.PendingScanStore
import at.example.einkauf.data.sync.ProductCache
import at.example.einkauf.data.sync.QueuedChange
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Room-backed implementations of the sync store interfaces. */
class RoomPendingScanStore(private val dao: PendingScanDao) : PendingScanStore {
    override suspend fun add(scan: PendingScan) = dao.insert(
        PendingScanEntity(scan.clientEventId, scan.ean, scan.mode, scan.quantity, scan.scannedAt, scan.listId),
    )
    override suspend fun all() = dao.all().map { PendingScan(it.clientEventId, it.ean, it.mode, it.quantity, it.scannedAt, it.listId) }
    override suspend fun remove(clientEventIds: Collection<String>) {
        clientEventIds.chunked(500).forEach { dao.delete(it) }
    }
    override suspend fun removeIfPending(clientEventId: String) = dao.delete(listOf(clientEventId)) > 0
    override fun count(): Flow<Int> = dao.count()
}

class RoomItemChangeStore(private val dao: PendingItemChangeDao) : ItemChangeStore {
    override suspend fun add(change: ItemChange) = dao.insert(
        PendingItemChangeEntity(
            itemId = change.itemId,
            baseVersion = change.baseVersion,
            status = change.status?.apiValue,
            quantity = change.quantity,
            name = change.name,
            changedAtMillis = change.changedAtMillis,
        ),
    )
    override suspend fun all() = queued().map { it.change }
    override suspend fun queued() = dao.all().map {
        QueuedChange(it.id, ItemChange(it.itemId, it.baseVersion, it.status?.let(ItemStatus::fromApi), it.quantity, it.name, it.changedAtMillis))
    }
    override suspend fun removeForItem(itemId: String) = dao.deleteForItem(itemId)
    override suspend fun removeUpTo(itemId: String, maxId: Long) = dao.deleteUpTo(itemId, maxId)
    override suspend fun rebase(itemId: String, version: Int) = dao.rebase(itemId, version)
}

class RoomItemCache(private val dao: CachedItemDao) : ItemCache {
    override fun observe(listId: String): Flow<List<CachedItem>> = dao.observe(listId).map { rows -> rows.map { it.toModel() } }
    override suspend fun get(itemId: String) = dao.get(itemId)?.toModel()
    override suspend fun upsert(items: List<CachedItem>) = dao.upsert(items.map { it.toEntity() })
    override suspend fun delete(ids: Collection<String>) {
        ids.chunked(500).forEach { dao.delete(it) }
    }
    override suspend fun replaceList(listId: String, items: List<CachedItem>) = dao.replaceList(listId, items.map { it.toEntity() })
    override suspend fun retainLists(listIds: Set<String>) {
        if (listIds.isNotEmpty()) dao.retainLists(listIds.toList())
    }
    override fun openCount(): Flow<Int> = dao.openCount()
}

class RoomProductCache(private val dao: CachedProductDao) : ProductCache {
    override suspend fun get(ean: String) = dao.get(ean)?.let {
        CachedProduct(it.ean, it.name, Category.fromApi(it.category), it.needsName, it.isInstore)
    }
    override suspend fun upsert(product: CachedProduct) = dao.upsert(
        CachedProductEntity(product.ean, product.name, product.category.apiValue, product.needsName, product.isInstore),
    )
}

private fun CachedItemEntity.toModel() = CachedItem(
    id = id,
    listId = listId,
    ean = ean,
    name = name,
    quantity = quantity,
    category = Category.fromApi(category),
    status = ItemStatus.fromApi(status),
    checkedAt = checkedAt,
    version = version,
    needsName = needsName,
    addedByUserId = addedByUserId,
)

private fun CachedItem.toEntity() = CachedItemEntity(
    id = id,
    listId = listId,
    ean = ean,
    name = name,
    quantity = quantity,
    category = category.apiValue,
    status = status.apiValue,
    checkedAt = checkedAt,
    version = version,
    needsName = needsName,
    addedByUserId = addedByUserId,
)
