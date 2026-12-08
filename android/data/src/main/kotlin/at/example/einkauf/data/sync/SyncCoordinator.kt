package at.example.einkauf.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Schedules a background sync that runs once the network is available (WorkManager on Android). */
fun interface SyncScheduler {
    fun schedule()
}

/**
 * Sends queued work right away when possible and hands over to the
 * background scheduler otherwise (SPEC §7: "sofort, sonst bei Netzrückkehr").
 */
class SyncCoordinator(
    private val engine: SyncEngine,
    private val scheduler: SyncScheduler,
    private val scope: CoroutineScope,
) {
    private val _offline = MutableStateFlow(false)

    /** True after the last attempt failed for network reasons. */
    val offline: StateFlow<Boolean> = _offline

    fun kick() {
        scope.launch {
            val a = engine.flushScans()
            val b = engine.flushChanges()
            val failed = a == SyncOutcome.Retry || b == SyncOutcome.Retry
            _offline.value = failed
            if (failed) scheduler.schedule()
        }
    }

    /** Full sync of the given lists (worker, pull-to-refresh, app start). */
    suspend fun syncNow(listIds: List<String>): SyncOutcome {
        val outcome = engine.syncAll(listIds)
        _offline.value = outcome == SyncOutcome.Retry
        if (outcome == SyncOutcome.Retry) scheduler.schedule()
        return outcome
    }
}
