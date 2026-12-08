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
     * Removes a scan that was never sent. Waits for a running send, so a scan
     * that is already on its way is never reported as locally undone. A scan
     * whose request was attempted (the response may have been lost) is not
     * removed: the caller must send it and undo it on the server.
     */
    suspend fun cancelPending(clientEventId: String): Boolean = mutex.withLock {
        if (clientEventId in attempted) false else scans.removeIfPending(clientEventId)
    }

    /** Scans whose request left the device at least once (in memory; the server dedupes anyway). */
    private val attempted = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private suspend fun flushScansLocked(): SyncOutcome {
        val pending = scans.all()
        for (batch in ScanBatching.batches(pending)) {
            when (val outcome = sendScans(batch, splitOnBadRequest = true)) {
                SyncOutcome.Retry -> return outcome
                SyncOutcome.Done -> Unit
            }
        }
        return SyncOutcome.Done
    }

    private suspend fun sendScans(batch: List<PendingScan>, splitOnBadRequest: Boolean): SyncOutcome {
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
        val ids = batch.map { it.clientEventId }
        attempted += ids
        val response = try {
            api.scans.submitScans(request)
        } catch (e: IOException) {
            // No connection at all: the request never left the device, a local undo stays possible.
            if (e.neverSent()) attempted -= ids.toSet()
            return SyncOutcome.Retry
        } catch (e: SerializationException) {
            return SyncOutcome.Retry
        }
        // An error answer means the batch was not applied (the server commits only with 200).
        if (!response.isSuccessful) attempted -= ids.toSet()
        return when {
            response.isSuccessful -> {
                val results = response.body()?.results.orEmpty()
                val done = mutableListOf<String>()
                for (r in results) {
                    if (!ScanBatching.isFinal(r.status.value)) continue
                    done += r.clientEventId.toString()
                    r.product?.let { products.upsert(it.toCached()) }
                    val item = r.item
                    if (item != null) {
                        if (r.status.value == "removed") items.delete(listOf(item.id.toString())) else items.upsertKeepingLocal(listOf(item.toCached()), changes)
                    }
                    _results.tryEmit(r)
                }
                scans.remove(done)
                attempted -= done.toSet()
                SyncOutcome.Done
            }
            // 400 would never succeed. Send the events one by one so only the rejected one is dropped.
            response.code() == 400 && splitOnBadRequest && batch.size > 1 -> {
                for (scan in batch) {
                    val outcome = sendScans(listOf(scan), splitOnBadRequest = false)
                    if (outcome == SyncOutcome.Retry) return outcome
                }
                SyncOutcome.Done
            }
            response.code() == 400 -> {
                scans.remove(batch.map { it.clientEventId })
                attempted -= batch.map { it.clientEventId }.toSet()
                SyncOutcome.Done
            }
            else -> SyncOutcome.Retry
        }
    }

    private suspend fun flushChangesLocked(): SyncOutcome {
        for ((itemId, rows) in changes.queued().groupBy { it.change.itemId }) {
            val change = ItemSync.coalesce(rows.map { it.change }).single()
            val sentUpTo = rows.maxOf { it.id }
            val outcome = sendChange(change, allowRetry = true) { changes.removeUpTo(itemId, sentUpTo) }
            if (outcome == SyncOutcome.Retry) return outcome
        }
        return SyncOutcome.Done
    }

    /**
     * Sends one coalesced change. `settled` removes the rows it covered; it
     * runs before the server state is written to the cache, so taps made
     * while the request was in flight are rebased onto the new version and
     * stay visible.
     */
    private suspend fun sendChange(change: ItemChange, allowRetry: Boolean, settled: suspend () -> Unit): SyncOutcome {
        val request = UpdateItemRequest(
            version = change.baseVersion,
            status = change.status?.let { if (it == ItemStatus.CHECKED) at.example.einkauf.api.models.ItemStatus.CHECKED else at.example.einkauf.api.models.ItemStatus.OPEN },
            quantity = change.quantity,
            name = change.name,
        )
        val response = transport { api.items.updateItem(UUID.fromString(change.itemId), request) } ?: return SyncOutcome.Retry
        return when {
            response.isSuccessful -> {
                settled()
                response.body()?.let { server ->
                    // Re-opening can merge into another open item: the original row is gone on the server.
                    if (server.id.toString() != change.itemId) {
                        items.delete(listOf(change.itemId))
                        changes.removeForItem(change.itemId)
                    }
                    acceptServer(server.toCached())
                }
                SyncOutcome.Done
            }
            response.code() == 409 -> {
                val server = api.conflict(response)?.item?.toCached() ?: return SyncOutcome.Retry
                when (val resolution = ItemSync.resolveConflict(change, server.toState())) {
                    is ConflictResolution.Retry ->
                        if (allowRetry) {
                            sendChange(resolution.change, allowRetry = false, settled)
                        } else {
                            changes.rebase(change.itemId, server.version)
                            SyncOutcome.Retry
                        }
                    ConflictResolution.TakeServer -> {
                        settled()
                        acceptServer(server)
                        SyncOutcome.Done
                    }
                }
            }
            response.code() == 404 -> {
                items.delete(listOf(change.itemId))
                changes.removeForItem(change.itemId)
                SyncOutcome.Done
            }
            response.code() in 400..499 && response.code() != 429 && response.code() != 401 -> {
                settled()
                items.reapplyQueued(setOf(change.itemId), changes)
                SyncOutcome.Done
            }
            else -> SyncOutcome.Retry
        }
    }

    private suspend fun acceptServer(server: CachedItem) {
        changes.rebase(server.id, server.version)
        items.upsertKeepingLocal(listOf(server), changes)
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
        items.reapplyQueued(null, changes)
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

/** Failures that happen before any byte of the request reached the server. */
private fun IOException.neverSent(): Boolean =
    this is java.net.ConnectException || this is java.net.UnknownHostException || this is java.net.NoRouteToHostException
