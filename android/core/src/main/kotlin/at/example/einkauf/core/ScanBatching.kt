package at.example.einkauf.core

/** Offline scan queue rules (SPEC §5.2, §7 Offline). */
object ScanBatching {
    const val MAX_EVENTS_PER_REQUEST = 100

    fun <T> batches(pending: List<T>): List<List<T>> = pending.chunked(MAX_EVENTS_PER_REQUEST)

    /** Results that mean the server has the event for good: remove it from the queue. */
    fun isFinal(status: String): Boolean = status in setOf("added", "incremented", "removed", "decremented", "not_on_list", "invalid", "duplicate")
}
