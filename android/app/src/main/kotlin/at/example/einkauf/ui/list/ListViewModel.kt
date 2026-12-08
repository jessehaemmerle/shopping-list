package at.example.einkauf.ui.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import at.example.einkauf.api.models.Suggestion
import at.example.einkauf.core.Category
import at.example.einkauf.core.CategoryGroup
import at.example.einkauf.core.ItemStatus
import at.example.einkauf.core.ListLayout
import at.example.einkauf.data.events.EventStream
import at.example.einkauf.data.events.ServerEvent
import at.example.einkauf.data.prefs.SessionStore
import at.example.einkauf.data.repo.ListRepository
import at.example.einkauf.data.sync.CachedItem
import at.example.einkauf.data.sync.SyncCoordinator
import at.example.einkauf.ui.scan.ListOption
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Deleting is online-only (no delete queue on the device, see docs/DECISIONS.md). */
class DeleteNeedsNetwork : Exception()

data class ListUiState(
    val lists: List<ListOption> = emptyList(),
    val selectedListId: String? = null,
    val open: List<CategoryGroup<CachedItem>> = emptyList(),
    val checked: List<CachedItem> = emptyList(),
    /** Shopping mode order: open items by shop category, checked ones at the bottom. */
    val shopping: List<CachedItem> = emptyList(),
    val refreshing: Boolean = false,
    val offline: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class ListViewModel @Inject constructor(
    private val repo: ListRepository,
    private val session: SessionStore,
    private val sync: SyncCoordinator,
    private val events: EventStream,
) : ViewModel() {
    private val refreshing = MutableStateFlow(false)
    private val _errors = MutableSharedFlow<Throwable>(extraBufferCapacity = 4)
    val errors: SharedFlow<Throwable> = _errors

    private val selected: Flow<String?> = combine(repo.lists, session.info) { lists, info ->
        info.selectedListId?.takeIf { id -> lists.any { it.id.toString() == id } }
            ?: lists.firstOrNull { it.isDefault }?.id?.toString()
    }.distinctUntilChanged()

    private val items: Flow<List<CachedItem>> = selected.flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repo.observeItems(id) }

    val state: StateFlow<ListUiState> = combine(repo.lists, selected, items, refreshing, sync.offline) { lists, sel, rows, r, offline ->
        val status = { i: CachedItem -> i.status }
        val category = { i: CachedItem -> i.category }
        val name = { i: CachedItem -> i.name }
        ListUiState(
            lists = lists.map { ListOption(it.id.toString(), it.name, it.isDefault) },
            selectedListId = sel,
            open = ListLayout.groupOpen(rows, category, status, name),
            checked = rows.filter { it.status == ItemStatus.CHECKED }.sortedBy { it.name.lowercase() },
            shopping = ListLayout.shoppingOrder(rows, category, status, name),
            refreshing = r,
            offline = offline,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ListUiState())

    private val query = MutableStateFlow("")
    val suggestions: StateFlow<List<Suggestion>> = query
        .debounce(200)
        .distinctUntilChanged()
        .map { q -> runCatching { repo.suggestions(q) }.getOrDefault(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        // First load, and again whenever the account or household changes (the VM outlives sign-out).
        session.info.map { it.householdId }.distinctUntilChanged().filterNotNull().onEach { refresh() }.launchIn(viewModelScope)
    }

    fun refresh() {
        viewModelScope.launch {
            refreshing.value = true
            try {
                val ids = repo.refreshLists().map { it.id.toString() }
                repo.sync(ids)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _errors.tryEmit(e)
            } finally {
                refreshing.value = false
            }
        }
    }

    /**
     * Live updates while the list is visible (SPEC §6 SSE). The screen
     * collects this only while it is started; after each (re)connect a delta
     * sync closes the gap.
     */
    fun live(): Flow<Unit> = events.events().map { event -> apply(event) }

    /** Never throws: a failing event must not end the live stream. */
    private suspend fun apply(event: ServerEvent) {
        try {
            when (event) {
                ServerEvent.Connected -> repo.sync(repo.lists.value.map { it.id.toString() })
                is ServerEvent.ItemUpserted -> repo.applyRemote(event.payload.item)
                is ServerEvent.ItemDeleted -> repo.applyRemoteDelete(event.payload.id.toString())
                is ServerEvent.ListChanged -> repo.refreshLists()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // The next (re)connect runs a delta sync and catches up.
        }
    }

    fun select(id: String) = viewModelScope.launch { session.selectList(id) }

    fun toggle(item: CachedItem) = launchCatching {
        repo.setStatus(item, if (item.status == ItemStatus.OPEN) ItemStatus.CHECKED else ItemStatus.OPEN)
    }

    fun setQuantity(item: CachedItem, quantity: Int) = launchCatching { repo.setQuantity(item, quantity) }

    fun rename(item: CachedItem, name: String) = launchCatching { repo.rename(item, name) }

    /** Name and quantity from the edit dialog as one change (unchanged fields are skipped by the repository). */
    fun edit(item: CachedItem, name: String, quantity: Int) = launchCatching { repo.update(item.id, name = name, quantity = quantity) }

    fun delete(item: CachedItem) = launchCatching {
        try {
            repo.delete(item)
        } catch (e: java.io.IOException) {
            throw DeleteNeedsNetwork()
        }
    }

    fun clearChecked() = launchCatching { state.value.selectedListId?.let { repo.clearChecked(it) } }

    fun onQuery(text: String) {
        query.value = text
    }

    fun add(name: String, quantity: Int, category: Category?) = launchCatching {
        val listId = state.value.selectedListId ?: return@launchCatching
        repo.add(listId, name, quantity, category)
        query.value = ""
    }

    private fun launchCatching(block: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            _errors.tryEmit(e)
        }
    }
}
