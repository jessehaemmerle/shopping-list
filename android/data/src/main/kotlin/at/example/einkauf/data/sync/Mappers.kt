package at.example.einkauf.data.sync

import at.example.einkauf.api.models.Item
import at.example.einkauf.api.models.Product
import at.example.einkauf.core.Category
import at.example.einkauf.core.ItemState
import at.example.einkauf.core.ItemStatus

fun Item.toCached(): CachedItem = CachedItem(
    id = id.toString(),
    listId = listId.toString(),
    ean = ean,
    name = name,
    quantity = quantity,
    category = Category.fromApi(category.value),
    status = ItemStatus.fromApi(status.value),
    checkedAt = checkedAt,
    version = version,
    needsName = needsName,
    addedByUserId = addedByUserId?.toString(),
)

fun Product.toCached(): CachedProduct = CachedProduct(
    ean = ean,
    name = name,
    category = Category.fromApi(category.value),
    needsName = needsName,
    isInstore = isInstore,
)

fun CachedItem.toState(): ItemState = ItemState(id, version, status, quantity, name)
