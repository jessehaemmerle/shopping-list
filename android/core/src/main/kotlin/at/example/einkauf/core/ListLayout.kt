package at.example.einkauf.core

data class CategoryGroup<T>(val category: Category, val items: List<T>)

/** Grouping and ordering of list items (SPEC §7 "Liste" and "Einkaufsmodus"). */
object ListLayout {
    /** Open items grouped by category in shop order, names sorted (German collation-ish). */
    fun <T> groupOpen(items: List<T>, category: (T) -> Category, status: (T) -> ItemStatus, name: (T) -> String): List<CategoryGroup<T>> =
        items.filter { status(it) == ItemStatus.OPEN }
            .groupBy(category)
            .toSortedMap(compareBy { it.ordinal })
            .map { (cat, list) -> CategoryGroup(cat, list.sortedBy { sortKey(name(it)) }) }

    /** Shopping mode: open items in shop order first, checked ones at the bottom. */
    fun <T> shoppingOrder(items: List<T>, category: (T) -> Category, status: (T) -> ItemStatus, name: (T) -> String): List<T> =
        items.sortedWith(
            compareBy<T> { status(it) == ItemStatus.CHECKED }
                .thenBy { category(it).ordinal }
                .thenBy { sortKey(name(it)) },
        )

    private fun sortKey(name: String): String = name.lowercase()
        .replace("ä", "a").replace("ö", "o").replace("ü", "u").replace("ß", "ss")
}
