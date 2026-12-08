package at.example.einkauf.data

import at.example.einkauf.core.ItemChange
import at.example.einkauf.core.ItemStatus
import at.example.einkauf.data.api.ApiFactory
import at.example.einkauf.data.api.TokenProvider
import at.example.einkauf.core.Category
import at.example.einkauf.data.sync.CachedItem
import at.example.einkauf.data.sync.PendingScan
import at.example.einkauf.data.sync.SyncEngine
import at.example.einkauf.data.sync.SyncOutcome
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.Collections
import java.util.UUID

/**
 * Phase 5 acceptance on the JVM: "10 Scans im Flugmodus → Netz an → genau
 * 10 Events, keine Duplikate", plus the conflict rules of SPEC §5.4.
 */
class SyncEngineTest {
    private lateinit var server: MockWebServer
    private val received = Collections.synchronizedList(mutableListOf<String>())
    private val processed = Collections.synchronizedSet(mutableSetOf<String>())
    @Volatile private var online = false
    @Volatile private var dropFirstResponse = false
    /** Runs on the server thread while a PATCH is "in flight" (simulates a tap during the request). */
    @Volatile private var duringPatch: (() -> Unit)? = null
    private val listId = UUID.randomUUID().toString()

    private val scans = FakeScanStore()
    private val changes = FakeChangeStore()
    private val items = FakeItemCache()
    private val products = FakeProductCache()
    private val cursors = FakeCursorStore()
    private lateinit var engine: SyncEngine

    private fun item(id: String, ean: String?, quantity: Int, version: Int = 1, status: String = "open") = """
        {"id":"$id","list_id":"$listId","ean":${ean?.let { "\"$it\"" } ?: "null"},"name":"Milch","quantity":$quantity,"category":"milchprodukte",
         "status":"$status","checked_at":null,"added_by_user_id":null,"version":$version,"needs_name":false,
         "created_at":"2026-12-08T10:00:00.000Z","updated_at":"2026-12-08T10:00:00.000Z"}
    """.trimIndent()

    private val serverItems = mutableMapOf<String, Pair<Int, String>>() // id -> version, status

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!online) return MockResponse.Builder().onRequestStart(SocketEffect.CloseSocket()).build()
                val path = request.url.encodedPath
                return when {
                    path == "/v1/scans" -> {
                        val events = Json.parseToJsonElement(request.body!!.utf8()).jsonObject["events"]!!.jsonArray
                        val results = events.map { e ->
                            val id = e.jsonObject["client_event_id"]!!.jsonPrimitive.content
                            received += id
                            val status = if (processed.add(id)) "added" else "added" // idempotent: same answer
                            """{"client_event_id":"$id","status":"$status","item":${item(UUID.randomUUID().toString(), e.jsonObject["ean"]!!.jsonPrimitive.content, 1)},"product":null}"""
                        }
                        if (dropFirstResponse) {
                            dropFirstResponse = false
                            // The server processed the batch, but the answer never reaches the phone.
                            return MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
                        }
                        MockResponse.Builder().code(200).addHeader("content-type", "application/json").body("""{"results":[${results.joinToString(",")}]}""").build()
                    }
                    path.startsWith("/v1/items/") && request.method == "PATCH" -> {
                        val id = path.removePrefix("/v1/items/")
                        duringPatch?.let { duringPatch = null; it() }
                        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
                        val (version, status) = serverItems[id]!!
                        if (body["version"]!!.jsonPrimitive.content.toInt() != version) {
                            MockResponse.Builder().code(409).addHeader("content-type", "application/json")
                                .body("""{"error":{"code":"version_conflict","message":"x"},"item":${item(id, null, 7, version, status)}}""").build()
                        } else {
                            val newStatus = body["status"]?.jsonPrimitive?.content ?: status
                            serverItems[id] = version + 1 to newStatus
                            MockResponse.Builder().code(200).addHeader("content-type", "application/json").body(item(id, null, 7, version + 1, newStatus)).build()
                        }
                    }
                    path == "/v1/lists/$listId/items" -> {
                        val since = request.url.queryParameter("since")
                        val body = if (since == null) {
                            """{"items":[${item("11111111-1111-7111-8111-111111111111", "4012345678901", 2)}],"deleted":[],"cursor":"v1.10.1","reset":false}"""
                        } else {
                            """{"items":[],"deleted":["11111111-1111-7111-8111-111111111111"],"cursor":"v1.12.2","reset":false}"""
                        }
                        MockResponse.Builder().code(200).addHeader("content-type", "application/json").body(body).build()
                    }
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
        val tokens = object : TokenProvider {
            override fun token() = "test-token"
            override fun onUnauthorized(requestToken: String?) {}
        }
        engine = SyncEngine(ApiFactory(server.url("/").toString(), tokens, "Einkauf-Test"), scans, changes, items, products, cursors)
    }

    @After
    fun tearDown() = server.close()

    private suspend fun scanOffline(n: Int) = repeat(n) { i ->
        scans.add(PendingScan(UUID.randomUUID().toString(), "4012345678901", "add", 1, Instant.ofEpochMilli(1_000L + i).toString(), null))
    }

    @Test
    fun tenScansInAirplaneModeAreSentExactlyOnce() = runBlocking {
        scanOffline(10)
        assertEquals(SyncOutcome.Retry, engine.flushScans())
        assertEquals("offline: everything stays queued", 10, scans.all().size)

        online = true
        // Network is back: connectivity callback and WorkManager fire at the same time.
        val outcomes = listOf(async { engine.flushScans() }, async { engine.flushScans() }).awaitAll()
        assertTrue(outcomes.all { it == SyncOutcome.Done })
        assertEquals(10, received.size)
        assertEquals("no duplicates", 10, received.toSet().size)
        assertEquals(0, scans.all().size)
    }

    @Test
    fun lostResponseIsRetriedWithTheSameIds() = runBlocking {
        scanOffline(10)
        online = true
        dropFirstResponse = true
        assertEquals(SyncOutcome.Retry, engine.flushScans())
        assertEquals("unconfirmed scans stay queued", 10, scans.all().size)
        assertEquals(SyncOutcome.Done, engine.flushScans())
        assertEquals(0, scans.all().size)
        assertEquals("server saw every id twice, but only 10 distinct events", 10, processed.size)
        assertEquals(20, received.size)
    }

    @Test
    fun offlineCheckWinsOverConcurrentServerChange() = runBlocking {
        val id = UUID.randomUUID().toString()
        serverItems[id] = 3 to "open" // someone changed the quantity meanwhile
        changes.add(ItemChange(id, baseVersion = 1, status = ItemStatus.CHECKED, changedAtMillis = 1))
        online = true
        assertEquals(SyncOutcome.Done, engine.flushChanges())
        assertEquals(4 to "checked", serverItems[id])
        assertEquals(ItemStatus.CHECKED, items.get(id)!!.status)
        assertEquals("quantity comes from the server", 7, items.get(id)!!.quantity)
        assertTrue(changes.all().isEmpty())
    }

    @Test
    fun offlineQuantityChangeLosesAgainstServer() = runBlocking {
        val id = UUID.randomUUID().toString()
        serverItems[id] = 3 to "open"
        changes.add(ItemChange(id, baseVersion = 1, quantity = 1, changedAtMillis = 1))
        online = true
        assertEquals(SyncOutcome.Done, engine.flushChanges())
        assertEquals(3 to "open", serverItems[id])
        assertEquals(7, items.get(id)!!.quantity)
    }

    @Test
    fun tapDuringAnInFlightPatchIsKeptRebasedAndSentNext() = runBlocking {
        val id = UUID.randomUUID().toString()
        serverItems[id] = 1 to "open"
        val cached = CachedItem(id, listId, null, "Milch", 7, Category.MILCHPRODUKTE, ItemStatus.CHECKED, null, 1, false, null)
        items.upsert(listOf(cached))
        changes.add(ItemChange(id, baseVersion = 1, status = ItemStatus.CHECKED, changedAtMillis = 1))
        // While the "check" is on its way, the user unchecks again.
        duringPatch = {
            runBlocking {
                items.upsert(listOf(cached.copy(status = ItemStatus.OPEN)))
                changes.add(ItemChange(id, baseVersion = 1, status = ItemStatus.OPEN, changedAtMillis = 2))
            }
        }
        online = true
        assertEquals(SyncOutcome.Done, engine.flushChanges())
        assertEquals(2 to "checked", serverItems[id])
        assertEquals("the later tap is still queued", 1, changes.all().size)
        assertEquals("and rebased onto the server version", 2, changes.all().single().baseVersion)
        assertEquals("the server answer does not revert the visible tap", ItemStatus.OPEN, items.get(id)!!.status)

        assertEquals(SyncOutcome.Done, engine.flushChanges())
        assertEquals("sent without a conflict", 3 to "open", serverItems[id])
        assertTrue(changes.all().isEmpty())
        assertEquals(ItemStatus.OPEN, items.get(id)!!.status)
    }

    @Test
    fun deltaPullAppliesUpsertsAndDeletes() = runBlocking {
        online = true
        assertEquals(SyncOutcome.Done, engine.pull(listId))
        assertEquals(1, items.items.value.size)
        assertEquals("v1.10.1", cursors.get(listId))
        assertEquals(SyncOutcome.Done, engine.pull(listId))
        assertEquals(0, items.items.value.size)
        assertEquals("v1.12.2", cursors.get(listId))
    }

    @Test
    fun requestsCarryBearerAndOmitNullFields() = runBlocking {
        scans.add(PendingScan(UUID.randomUUID().toString(), "4012345678901", "add", 1, "2026-12-08T10:00:00Z", null))
        online = true
        engine.flushScans()
        val request = server.takeRequest()
        assertEquals("Bearer test-token", request.headers["Authorization"])
        val event = Json.parseToJsonElement(request.body!!.utf8()).jsonObject["events"]!!.jsonArray[0] as JsonObject
        assertTrue("list_id must be omitted, not null", "list_id" !in event)
        assertTrue(event["client_event_id"] !is JsonArray)
    }
}
