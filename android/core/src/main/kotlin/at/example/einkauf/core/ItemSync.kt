package at.example.einkauf.core

enum class ItemStatus(val apiValue: String) {
    OPEN("open"),
    CHECKED("checked"),
    ;

    companion object {
        fun fromApi(value: String): ItemStatus = if (value == CHECKED.apiValue) CHECKED else OPEN
    }
}

/** Minimal view of a list item for sync decisions. */
data class ItemState(
    val id: String,
    val version: Int,
    val status: ItemStatus,
    val quantity: Int,
    val name: String,
)

/** An offline change of an item (SPEC §5.4), queued in `pending_item_changes`. */
data class ItemChange(
    val itemId: String,
    val baseVersion: Int,
    val status: ItemStatus? = null,
    val quantity: Int? = null,
    val name: String? = null,
    val changedAtMillis: Long,
)

sealed interface ConflictResolution {
    /** Send the change again on top of the server version. */
    data class Retry(val change: ItemChange) : ConflictResolution

    /** Drop the local change and keep the server state. */
    data object TakeServer : ConflictResolution
}

object ItemSync {
    /**
     * Merges queued changes of the same item: later values win field by
     * field, the base version of the first change is kept.
     */
    fun coalesce(changes: List<ItemChange>): List<ItemChange> =
        changes.groupBy { it.itemId }.map { (_, list) ->
            list.sortedBy { it.changedAtMillis }.reduce { acc, c ->
                acc.copy(
                    status = c.status ?: acc.status,
                    quantity = c.quantity ?: acc.quantity,
                    name = c.name ?: acc.name,
                    changedAtMillis = c.changedAtMillis,
                )
            }
        }

    /**
     * Version conflict (409): a local "checked" always wins (checking off is
     * never lost); quantities, names and un-checking come from the server.
     */
    fun resolveConflict(local: ItemChange, server: ItemState): ConflictResolution =
        if (local.status == ItemStatus.CHECKED && server.status != ItemStatus.CHECKED) {
            ConflictResolution.Retry(ItemChange(local.itemId, server.version, status = ItemStatus.CHECKED, changedAtMillis = local.changedAtMillis))
        } else {
            ConflictResolution.TakeServer
        }

    /** Applies a change to a cached item for the optimistic UI. */
    fun applyLocally(item: ItemState, change: ItemChange): ItemState = item.copy(
        status = change.status ?: item.status,
        quantity = change.quantity ?: item.quantity,
        name = change.name ?: item.name,
    )
}
