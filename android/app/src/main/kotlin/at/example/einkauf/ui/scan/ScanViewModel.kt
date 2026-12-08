package at.example.einkauf.ui.scan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import at.example.einkauf.api.models.ScanResult
import at.example.einkauf.api.models.ScanStatus
import at.example.einkauf.core.BarcodeNormalizer
import at.example.einkauf.core.DuplicateScanFilter
import at.example.einkauf.data.prefs.SessionStore
import at.example.einkauf.data.repo.ListRepository
import at.example.einkauf.data.repo.LocalScan
import at.example.einkauf.data.repo.ScanRepository
import at.example.einkauf.data.repo.UndoOutcome
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import javax.inject.Inject

sealed interface BannerContent {
    data class Added(val name: String, val quantity: Int) : BannerContent
    data class Unknown(val quantity: Int) : BannerContent
    data class Removed(val name: String) : BannerContent
    data class NotOnList(val name: String) : BannerContent
    data object SavedOffline : BannerContent
    data object Undone : BannerContent
    data object UndoExpired : BannerContent
}

data class Banner(val clientEventId: String?, val content: BannerContent, val undoable: Boolean)

data class ListOption(val id: String, val name: String, val isDefault: Boolean)

data class ScanControls(
    val addMode: Boolean = true,
    val quantity: Int = 1,
    val torch: Boolean = false,
    val torchAvailable: Boolean = false,
    val cameraUnavailable: Boolean = false,
    val manualError: Boolean = false,
)

data class ScanUiState(
    val controls: ScanControls = ScanControls(),
    val banner: Banner? = null,
    val lists: List<ListOption> = emptyList(),
    val selectedListId: String? = null,
    val pendingCount: Int = 0,
)

@HiltViewModel
class ScanViewModel @Inject constructor(
    private val scans: ScanRepository,
    private val lists: ListRepository,
    private val session: SessionStore,
    private val feedback: Feedback,
) : ViewModel() {
    private val controls = MutableStateFlow(ScanControls())
    private val banner = MutableStateFlow<Banner?>(null)
    private val filter = DuplicateScanFilter()
    private var bannerJob: Job? = null

    /** Results that arrived for scans we are still waiting on. */
    private val awaiting = mutableMapOf<String, CompletableDeferred<ScanResult>>()

    val state: StateFlow<ScanUiState> = combine(
        controls,
        banner,
        lists.lists,
        session.info,
        scans.pendingCount,
    ) { c, b, l, info, pending ->
        val options = l.map { ListOption(it.id.toString(), it.name, it.isDefault) }
        val selected = info.selectedListId?.takeIf { id -> options.any { it.id == id } } ?: options.firstOrNull { it.isDefault }?.id
        ScanUiState(c, b, options, selected, pending)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ScanUiState())

    init {
        viewModelScope.launch {
            scans.results.collect { r -> awaiting.remove(r.clientEventId.toString())?.complete(r) }
        }
        // Reload the lists for the current household (also after a sign-in or household switch).
        session.info.map { it.householdId }.distinctUntilChanged().filterNotNull()
            .onEach { lists.refreshLists() }
            .launchIn(viewModelScope)
    }

    fun setAddMode(add: Boolean) = controls.update { it.copy(addMode = add) }
    fun setQuantity(q: Int) = controls.update { it.copy(quantity = q.coerceIn(1, 99)) }
    fun toggleTorch() = controls.update { it.copy(torch = !it.torch) }
    fun torchAvailable(available: Boolean) = controls.update { it.copy(torchAvailable = available, torch = it.torch && available) }
    fun cameraUnavailable() = controls.update { it.copy(cameraUnavailable = true) }
    fun selectList(id: String) = viewModelScope.launch { session.selectList(id) }
    fun clearManualError() = controls.update { it.copy(manualError = false) }

    /** Camera detections: invalid codes are ignored silently, the same code within 2 s once. */
    fun onDetected(code: DetectedBarcode) {
        val normalized = BarcodeNormalizer.normalize(code.raw, code.symbology) ?: return
        if (!filter.accept(normalized.ean)) return
        submit(normalized.ean)
    }

    /** "EAN eintippen": returns false (and shows an error) for invalid input. */
    fun onManualEntry(input: String): Boolean {
        val normalized = BarcodeNormalizer.normalize(input, null)
        if (normalized == null) {
            controls.update { it.copy(manualError = true) }
            return false
        }
        submit(normalized.ean)
        return true
    }

    private fun submit(ean: String) {
        val c = controls.value
        val listId = state.value.selectedListId
        viewModelScope.launch {
            // Register before queueing: the server answer can arrive before submit() returns.
            val id = UUID.randomUUID().toString()
            val waiter = CompletableDeferred<ScanResult>()
            awaiting[id] = waiter
            val local = scans.submit(ean, c.addMode, c.quantity, listId, clientEventId = id)
            val cached = local.cached
            if (cached != null) {
                show(local, localContent(local))
                if (cached.needsName && local.mode == "add") feedback.unknown() else feedback.success()
                // Refine with the server answer (merged quantity) when it comes.
                withTimeoutOrNull(5_000) { waiter.await() }?.let { result -> serverContent(result, local)?.let { refine(local, it) } }
            } else {
                val result = withTimeoutOrNull(1_500) { waiter.await() }
                // No answer yet: saved locally. An answer without content (invalid, duplicate): no banner, no haptic.
                val content = if (result == null) BannerContent.SavedOffline else serverContent(result, local)
                if (content != null) {
                    if (content is BannerContent.Unknown) feedback.unknown() else feedback.success()
                    show(local, content)
                }
            }
            awaiting.remove(local.clientEventId)
        }
    }

    private fun localContent(local: LocalScan): BannerContent {
        val p = local.cached!!
        return when {
            local.mode == "remove" -> BannerContent.Removed(p.name)
            p.needsName -> BannerContent.Unknown(local.quantity)
            else -> BannerContent.Added(p.name, local.quantity)
        }
    }

    private fun serverContent(r: ScanResult, local: LocalScan): BannerContent? {
        val name = r.item?.name ?: r.product?.name ?: local.ean
        return when (r.status) {
            ScanStatus.ADDED, ScanStatus.INCREMENTED ->
                if (r.item?.needsName == true) BannerContent.Unknown(r.item?.quantity ?: local.quantity)
                else BannerContent.Added(name, r.item?.quantity ?: local.quantity)
            ScanStatus.REMOVED, ScanStatus.DECREMENTED -> BannerContent.Removed(name)
            ScanStatus.NOT_ON_LIST -> BannerContent.NotOnList(name)
            ScanStatus.INVALID, ScanStatus.DUPLICATE -> null
        }
    }

    private fun show(local: LocalScan, content: BannerContent) {
        banner.value = Banner(local.clientEventId, content, undoable = content !is BannerContent.NotOnList)
        bannerJob?.cancel()
        bannerJob = viewModelScope.launch {
            delay(BANNER_MILLIS)
            banner.update { if (it?.clientEventId == local.clientEventId) null else it }
        }
    }

    private fun refine(local: LocalScan, content: BannerContent) = banner.update {
        if (it?.clientEventId == local.clientEventId) it.copy(content = content, undoable = content !is BannerContent.NotOnList) else it
    }

    fun undo() {
        val current = banner.value ?: return
        val id = current.clientEventId ?: return
        bannerJob?.cancel()
        banner.value = current.copy(undoable = false)
        viewModelScope.launch {
            val outcome = runCatching { scans.undo(id) }.getOrNull()
            val content = if (outcome == UndoOutcome.Undone) BannerContent.Undone else BannerContent.UndoExpired
            banner.value = Banner(null, content, undoable = false)
            // A scan that was undone may be scanned again right away.
            filter.reset()
            delay(1_500)
            banner.update { if (it?.clientEventId == null) null else it }
        }
    }

    fun dismissBanner() {
        bannerJob?.cancel()
        banner.value = null
    }

    companion object {
        const val BANNER_MILLIS = 4_000L
    }
}
