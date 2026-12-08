package at.example.einkauf.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateScanFilterTest {
    @Test
    fun ignoresSameCodeWithinTwoSeconds() {
        var now = 0L
        val filter = DuplicateScanFilter(clock = { now })
        assertTrue(filter.accept("4012345678901"))
        now = 1_500
        assertFalse(filter.accept("4012345678901"))
        now = 1_600
        assertTrue("a different code is accepted at once", filter.accept("5000159407236"))
        now = 1_700
        assertTrue(filter.accept("4012345678901"))
        now = 3_000
        assertFalse("still in view: the window restarts", filter.accept("4012345678901"))
        now = 5_100
        assertTrue(filter.accept("4012345678901"))
    }
}

class ItemSyncTest {
    private val server = ItemState("i1", version = 5, status = ItemStatus.OPEN, quantity = 3, name = "Milch")

    @Test
    fun checkedWinsOnConflict() {
        val local = ItemChange("i1", baseVersion = 2, status = ItemStatus.CHECKED, changedAtMillis = 10)
        assertEquals(
            ConflictResolution.Retry(ItemChange("i1", baseVersion = 5, status = ItemStatus.CHECKED, changedAtMillis = 10)),
            ItemSync.resolveConflict(local, server),
        )
    }

    @Test
    fun quantitiesComeFromTheServer() {
        val local = ItemChange("i1", baseVersion = 2, quantity = 9, changedAtMillis = 10)
        assertEquals(ConflictResolution.TakeServer, ItemSync.resolveConflict(local, server))
    }

    @Test
    fun alreadyCheckedOnServer() {
        val local = ItemChange("i1", baseVersion = 2, status = ItemStatus.CHECKED, changedAtMillis = 10)
        assertEquals(ConflictResolution.TakeServer, ItemSync.resolveConflict(local, server.copy(status = ItemStatus.CHECKED)))
    }

    @Test
    fun uncheckLosesAgainstServerChecked() {
        val local = ItemChange("i1", baseVersion = 2, status = ItemStatus.OPEN, changedAtMillis = 10)
        assertEquals(ConflictResolution.TakeServer, ItemSync.resolveConflict(local, server.copy(status = ItemStatus.CHECKED)))
    }

    @Test
    fun coalescesChangesPerItem() {
        val merged = ItemSync.coalesce(
            listOf(
                ItemChange("i1", 2, status = ItemStatus.CHECKED, changedAtMillis = 1),
                ItemChange("i2", 7, quantity = 4, changedAtMillis = 2),
                ItemChange("i1", 2, quantity = 2, changedAtMillis = 3),
                ItemChange("i1", 2, status = ItemStatus.OPEN, changedAtMillis = 4),
            ),
        ).associateBy { it.itemId }
        assertEquals(ItemChange("i1", 2, status = ItemStatus.OPEN, quantity = 2, changedAtMillis = 4), merged["i1"])
        assertEquals(4, merged["i2"]!!.quantity)
    }

    @Test
    fun appliesLocally() {
        val after = ItemSync.applyLocally(server, ItemChange("i1", 5, status = ItemStatus.CHECKED, changedAtMillis = 1))
        assertEquals(ItemStatus.CHECKED, after.status)
        assertEquals(3, after.quantity)
    }
}

class ListLayoutTest {
    data class I(val name: String, val category: Category, val status: ItemStatus = ItemStatus.OPEN)

    private val items = listOf(
        I("Zahnpasta", Category.DROGERIE),
        I("Äpfel", Category.OBST_GEMUESE),
        I("Bananen", Category.OBST_GEMUESE),
        I("Milch", Category.MILCHPRODUKTE, ItemStatus.CHECKED),
        I("Brot", Category.BROT_BACKWAREN),
    )

    @Test
    fun groupsOpenItemsInShopOrder() {
        val groups = ListLayout.groupOpen(items, { it.category }, { it.status }, { it.name })
        assertEquals(listOf(Category.OBST_GEMUESE, Category.BROT_BACKWAREN, Category.DROGERIE), groups.map { it.category })
        assertEquals(listOf("Äpfel", "Bananen"), groups[0].items.map { it.name })
    }

    @Test
    fun shoppingModePutsCheckedLast() {
        val order = ListLayout.shoppingOrder(items, { it.category }, { it.status }, { it.name }).map { it.name }
        assertEquals(listOf("Äpfel", "Bananen", "Brot", "Zahnpasta", "Milch"), order)
    }

    @Test
    fun categoriesMatchTheApi() {
        assertEquals(10, Category.entries.size)
        assertEquals(Category.TIEFKUEHL, Category.fromApi("tiefkuehl"))
        assertEquals(Category.SONSTIGES, Category.fromApi("unknown"))
    }
}

class ScanBatchingTest {
    @Test
    fun splitsIntoBatchesOf100() {
        assertEquals(listOf(100, 100, 50), ScanBatching.batches((1..250).toList()).map { it.size })
        assertTrue(ScanBatching.isFinal("duplicate"))
        assertFalse(ScanBatching.isFinal("unknown"))
    }
}
