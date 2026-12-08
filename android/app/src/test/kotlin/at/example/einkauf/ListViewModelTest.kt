package at.example.einkauf

import at.example.einkauf.core.Category
import at.example.einkauf.core.ItemStatus
import at.example.einkauf.data.events.EventStream
import at.example.einkauf.data.sync.CachedItem
import at.example.einkauf.testing.TestGraph
import at.example.einkauf.ui.list.ListViewModel
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
class ListViewModelTest {
    private lateinit var main: ExecutorCoroutineDispatcher
    private val listId = "0193a5a0-0000-7000-8000-0000000000b1"

    @Before
    fun setUp() {
        main = newSingleThreadContext("main")
        Dispatchers.setMain(main)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        main.close()
    }

    private fun item(n: Int, name: String, category: Category, status: ItemStatus = ItemStatus.OPEN) =
        CachedItem("0193a5a0-0000-7000-8000-00000000000$n", listId, null, name, 1, category, status, null, 1, false, null)

    @Test
    fun offlineCheckOffMovesItemDownInShoppingMode() = runBlocking {
        // Nothing listens on port 9: the device is offline.
        val g = TestGraph("http://127.0.0.1:9/", Files.createTempDirectory("lvm").toFile())
        g.session.signedIn("t", "u", "Anna", "h")
        g.session.setCachedLists("""[{"id":"$listId","name":"Einkaufsliste","is_default":true,"position":0,"open_count":3}]""")
        g.items.upsert(listOf(item(1, "Spülmittel", Category.DROGERIE), item(2, "Äpfel", Category.OBST_GEMUESE), item(3, "Milch", Category.MILCHPRODUKTE)))
        val vm = ListViewModel(g.listRepo, g.session, g.coordinator, EventStream(g.api))
        val collector = launch(main) { vm.state.collect { } }

        val loaded = withTimeout(5_000) { vm.state.first { it.shopping.size == 3 } }
        assertEquals("shop order (SPEC §4)", listOf("Äpfel", "Milch", "Spülmittel"), loaded.shopping.map { it.name })
        assertEquals(listOf(Category.OBST_GEMUESE, Category.MILCHPRODUKTE, Category.DROGERIE), loaded.open.map { it.category })

        launch(main) { vm.toggle(loaded.shopping.first()) }
        val after = withTimeout(5_000) { vm.state.first { s -> s.checked.isNotEmpty() && s.offline } }
        assertEquals(listOf("Milch", "Spülmittel", "Äpfel"), after.shopping.map { it.name })
        assertEquals(1, g.changes.all().size)
        collector.cancel()
    }
}
