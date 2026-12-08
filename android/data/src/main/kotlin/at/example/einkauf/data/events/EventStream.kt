package at.example.einkauf.data.events

import at.example.einkauf.api.models.SseItemDeleted
import at.example.einkauf.api.models.SseItemUpserted
import at.example.einkauf.api.models.SseListChanged
import at.example.einkauf.data.api.ApiFactory
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources

/** Live events of `/v1/events` (SPEC §6). */
sealed interface ServerEvent {
    /** Connection (re)established: the caller should delta-sync to catch up. */
    data object Connected : ServerEvent
    data class ItemUpserted(val payload: SseItemUpserted) : ServerEvent
    data class ItemDeleted(val payload: SseItemDeleted) : ServerEvent
    data class ListChanged(val payload: SseListChanged) : ServerEvent
}

class StreamClosed(val status: Int?) : Exception("SSE closed ${status ?: ""}")

/**
 * SSE via okhttp-sse. Reconnects with backoff (1 s → 30 s) while collected;
 * collection stops when the screen/app goes to the background, so no stream
 * runs in the background and push takes over (SPEC §5.5).
 */
class EventStream(private val api: ApiFactory) {
    /**
     * `retryWhen` only sees errors of the connection itself; an exception in
     * the collector propagates to it instead of being swallowed (which would
     * break flow exception transparency and loop forever).
     */
    fun events(): Flow<ServerEvent> = flow {
        var failures = 0
        emitAll(
            connectOnce()
                .onEach { if (it is ServerEvent.Connected) failures = 0 }
                .retryWhen { cause, _ ->
                    // 401 is handled by the token interceptor (sign-out); do not hammer the server.
                    if (cause is StreamClosed && cause.status == 401) return@retryWhen false
                    delay(minOf(30_000L, 1_000L shl failures.coerceAtMost(5)))
                    failures++
                    true
                }
                .catch { e -> if (!(e is StreamClosed && e.status == 401)) throw e },
        )
    }

    private fun connectOnce(): Flow<ServerEvent> = callbackFlow {
        val request = Request.Builder()
            .url(api.baseUrl + "v1/events")
            .header("Accept", "text/event-stream")
            .build()
        val listener = object : EventSourceListener() {
            override fun onOpen(eventSource: EventSource, response: Response) {
                trySend(ServerEvent.Connected)
            }

            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                val event = runCatching {
                    when (type) {
                        "item.upserted" -> ServerEvent.ItemUpserted(api.json.decodeFromString(SseItemUpserted.serializer(), data))
                        "item.deleted" -> ServerEvent.ItemDeleted(api.json.decodeFromString(SseItemDeleted.serializer(), data))
                        "list.changed" -> ServerEvent.ListChanged(api.json.decodeFromString(SseListChanged.serializer(), data))
                        else -> null
                    }
                }.getOrNull()
                if (event != null) trySend(event)
            }

            override fun onClosed(eventSource: EventSource) {
                close(StreamClosed(null))
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                close(t ?: StreamClosed(response?.code))
            }
        }
        val source = EventSources.createFactory(api.streamClient).newEventSource(request, listener)
        awaitClose { source.cancel() }
    }
}
