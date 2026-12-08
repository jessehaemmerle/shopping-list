package at.example.einkauf.data.sync

import at.example.einkauf.api.models.ScanBatchRequest
import at.example.einkauf.api.models.ScanEvent
import at.example.einkauf.api.models.ScanMode
import at.example.einkauf.api.models.ScanResult
import at.example.einkauf.api.models.UpdateItemRequest
import at.example.einkauf.core.ConflictResolution
import at.example.einkauf.core.ItemChange
import at.example.einkauf.core.ItemStatus
import at.example.einkauf.core.ItemSync
import at.example.einkauf.core.ScanBatching
import at.example.einkauf.data.api.ApiFactory
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import retrofit2.Response
import java.io.IOException
import java.util.UUID

sealed interface SyncOutcome {
    data object Done : SyncOutcome
    /** Network or server problem: try again later (WorkManager backoff). */
    data object Retry : SyncOutcome
}

/**
 * Offline-first synchronisation (SPEC §5.4, §7 Offline). Scans always go
 * through `pending_scans` first; one mutex makes sure two triggers (network
 * back, app resumed, worker) never send the same queue twice in parallel.
 * Re-sending after a lost response is safe: the backend is idempotent by
 * client_event_id.
 */
class SyncEngine(
    private val api: ApiFactory,
    private val scans: PendingScanStore,
    private val changes: ItemChangeStore,
    private val items: ItemCache,
    private val products: ProductCache,
    private val cursors: CursorStore,
) {
    private val mutex = Mutex()
    private val _results = MutableSharedFlow<ScanResult>(extraBufferCapacity = 64)

    /** Server results of sent scans, for the scan banner. */
    val results: SharedFlow<ScanResult> = _results

    suspend fun syncAll(listIds: List<String>): SyncOutcome = mutex.withLock {
        val a = flushScansLocked()
        val b = flushChangesLocked()
        var c: SyncOutcome = SyncOutcome.Done
        for (id in listIds) if (pullLocked(id) == SyncOutcome.Retry) c = SyncOutcome.Retry
        if (a == SyncOutcome.Retry || b == SyncOutcome.Retry || c == SyncOutcome.Retry) SyncOutcome.Retry else SyncOutcome.Done
    }

    suspend fun flushScans(): SyncOutcome = mutex.withLock { flushScansLocked() }

    suspend fun flushChanges(): SyncOutcome = mutex.withLock { flushChangesLocked() }

    suspend fun pull(listId: String): SyncOutcome = mutex.withLock { pullLocked(listId) }

    /**
     * Removes a scan that was not sent yet. Waits for a running send, so a
     * scan that is already on its way is never reported as locally undone.
     */
    suspend fun cancelPending(clientEventId: String): Boolean = mutex.withLock { scans.removeIfPending(clientEventId) }

    private suspend fun flushScansLocked(): SyncOutcome {
        val pending = scans.all()
        for (batch in ScanBatching.batches(pending)) {
            val request = ScanBatchRequest(
                events = batch.map {
                    ScanEvent(
                        clientEventId = UUID.fromString(it.clientEventId),
                        ean = it.ean,
                        mode = if (it.mode == "remove") ScanMode.REMOVE else ScanMode.ADD,
                        quantity = it.quantity,
                        scannedAt = it.scannedAt,
                        listId = it.listId?.let(UUID::fromString),
                    )
                },
            )
            val response = transport { api.scans.submitScans(request) } ?: return SyncOutcome.Retry
            when {
                response.isSuccessful -> {
                    val results = response.body()?.results.orEmpty()
                    val done = mutableListOf<String>()
                    for (r in results) {
                        if (!ScanBatching.isFinal(r.status.value)) continue
                        done += r.clientEventId.toString()
                        r.product?.let { products.upsert(it.toCached()) }
                        val item = r.item
                        if (item != null) {
                            if (r.status.value == "removed") items.delete(listOf(item.id.toString())) else items.upsert(listOf(item.toCached()))
                        }
                        _results.tryEmit(r)
                    }
                    scans.remove(done)
                }
                // 400 would never succeed: drop the batch instead of blocking the queue forever.
                response.code() == 400 -> scans.remove(batch.map { it.clientEventId })
                else -> return SyncOutcome.Retry
            }
        }
        return SyncOutcome.Done
    }

    private suspend fun flushChangesLocked(): SyncOutcome {
        for (change in ItemSync.coalesce(changes.all())) {
            when (val outcome = sendChange(change, allowRetry = true)) {
                SyncOutcome.Retry -> return outcome
                SyncOutcome.Done -> changes.removeForItem(change.itemId)
            }
        }
        return SyncOutcome.Done
    }

    private suspend fun sendChange(change: ItemChange, allowRetry: Boolean): SyncOutcome {
        val request = UpdateItemRequest(
            version = change.baseVersion,
            status = change.status?.let { if (it == ItemStatus.CHECKED) at.example.einkauf.api.models.ItemStatus.CHECKED else at.example.einkauf.api.models.ItemStatus.OPEN },
            quantity = change.quantity,
            name = change.name,
        )
        val response = transport { api.items.updateItem(UUID.fromString(change.itemId), request) } ?: return SyncOutcome.Retry
        return when {
            response.isSuccessful -> {
                response.body()?.let { items.upsert(listOf(it.toCached())) }
                SyncOutcome.Done
            }
            response.code() == 409 -> {
                val server = api.conflict(response)?.item ?: return SyncOutcome.Retry
                items.upsert(listOf(server.toCached()))
                when (val resolution = ItemSync.resolveConflict(change, server.toCached().toState())) {
                    is ConflictResolution.Retry -> if (allowRetry) sendChange(resolution.change, allowRetry = false) else SyncOutcome.Retry
                    ConflictResolution.TakeServer -> SyncOutcome.Done
                }
            }
            response.code() == 404 -> {
                items.delete(listOf(change.itemId))
                SyncOutcome.Done
            }
            response.code() in 400..499 && response.code() != 429 && response.code() != 401 -> SyncOutcome.Done
            else -> SyncOutcome.Retry
        }
    }

    private suspend fun pullLocked(listId: String): SyncOutcome {
        val since = cursors.get(listId)
        val response = transport { api.items.getListItems(UUID.fromString(listId), since) } ?: return SyncOutcome.Retry
        if (response.code() == 400 && since != null) {
            cursors.set(listId, null)
            return pullLocked(listId)
        }
        if (response.code() == 404) {
            items.replaceList(listId, emptyList())
            cursors.set(listId, null)
            return SyncOutcome.Done
        }
        val page = response.body() ?: return SyncOutcome.Retry
        val fresh = page.items.map { it.toCached() }
        if (since == null || page.reset) {
            items.replaceList(listId, fresh)
        } else {
            items.upsert(fresh)
            items.delete(page.deleted.map { it.toString() })
        }
        cursors.set(listId, page.cursor)
        // Keep not yet sent local changes visible (optimistic UI).
        for (change in ItemSync.coalesce(changes.all())) {
            val cached = items.get(change.itemId) ?: continue
            val applied = ItemSync.applyLocally(cached.toState(), change)
            items.upsert(listOf(cached.copy(status = applied.status, quantity = applied.quantity, name = applied.name)))
        }
        return SyncOutcome.Done
    }

    /**
     * Runs one HTTP call. Lost connections and truncated bodies (the server
     * may have processed the request) both mean "retry later"; re-sending is
     * safe because scans are idempotent and item changes carry a version.
     */
    private suspend fun <T> transport(call: suspend () -> Response<T>): Response<T>? = try {
        call()
    } catch (e: IOException) {
        null
    } catch (e: SerializationException) {
        null
    }
}
