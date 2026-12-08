package at.example.einkauf.data

import at.example.einkauf.api.models.CreateHouseholdRequest
import at.example.einkauf.api.models.Platform
import at.example.einkauf.api.models.SignUpRequest
import at.example.einkauf.core.ItemChange
import at.example.einkauf.core.ItemStatus
import at.example.einkauf.data.api.ApiFactory
import at.example.einkauf.data.api.TokenProvider
import at.example.einkauf.data.sync.PendingScan
import at.example.einkauf.data.sync.SyncEngine
import at.example.einkauf.data.sync.SyncOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlinx.coroutines.launch
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

/**
 * Generated client + SyncEngine against a running backend. Skipped unless
 * `-Deinkauf.liveUrl=http://127.0.0.1:3000` is set (see docs/SETUP.md).
 */
class LiveBackendTest {
    private val baseUrl: String? = System.getProperty("einkauf.liveUrl")?.takeIf { it.isNotBlank() }

    private class Device(baseUrl: String) {
        var token: String? = null
        val api = ApiFactory(baseUrl, object : TokenProvider {
            override fun token() = token
            override fun onUnauthorized(requestToken: String?) {}
        }, "Einkauf-LiveTest")
        val scans = FakeScanStore()
        val changes = FakeChangeStore()
        val items = FakeItemCache()
        val engine = SyncEngine(api, scans, changes, items, FakeProductCache(), FakeCursorStore())
    }

    @Test
    fun offlineScansConflictsAndDeltaSyncAgainstRealBackend() = runBlocking {
        assumeTrue("einkauf.liveUrl not set", baseUrl != null)
        val a = Device(baseUrl!!)
        val email = "android-live-${UUID.randomUUID()}@example.at"
        val auth = a.api.authApi.signUp(SignUpRequest(email, "android-live-pass", "Anna", Platform.ANDROID, "Pixel Test")).body()!!
        a.token = auth.token
        a.api.households.createHousehold(CreateHouseholdRequest("Live WG")).body()!!
        val listId = a.api.lists.getLists().body()!!.lists.single().id.toString()
        try {
            // 10 scans of a store-own EAN (no Open Food Facts lookup) while offline.
            repeat(10) { i ->
                a.scans.add(PendingScan(UUID.randomUUID().toString(), "2012345000001", "add", 1, Instant.now().plusMillis(i.toLong()).toString(), null))
            }
            val queued = a.scans.all()
            assertEquals(SyncOutcome.Done, a.engine.flushScans())
            // Lost response: the same 10 events arrive again.
            queued.forEach { a.scans.add(it) }
            assertEquals(SyncOutcome.Done, a.engine.flushScans())
            val history = a.api.scans.getScanHistory(50).body()!!.scans
            assertEquals("exactly 10 scan events on the server", 10, history.size)

            assertEquals(SyncOutcome.Done, a.engine.pull(listId))
            val item = a.items.items.value.values.single()
            assertEquals(10, item.quantity)
            assertEquals(true, item.needsName)

            // Second device changes the quantity; first device checks off offline with the old version.
            val b = Device(baseUrl)
            b.token = a.api.authApi.signIn(at.example.einkauf.api.models.SignInRequest(email, "android-live-pass", Platform.ANDROID, "Tablet")).body()!!.token
            b.engine.pull(listId)
            b.changes.add(ItemChange(item.id, item.version, quantity = 3, changedAtMillis = 1))
            assertEquals(SyncOutcome.Done, b.engine.flushChanges())
            a.changes.add(ItemChange(item.id, item.version, status = ItemStatus.CHECKED, changedAtMillis = 2))
            assertEquals(SyncOutcome.Done, a.engine.flushChanges())
            val final = a.api.items.getListItems(UUID.fromString(listId), null).body()!!.items.single()
            assertEquals("checked wins", "checked", final.status.value)
            assertEquals("quantity from the other device", 3, final.quantity)

            // Live: device B listens on SSE while device A scans.
            val received = kotlinx.coroutines.CompletableDeferred<Long>()
            val job = launch(kotlinx.coroutines.Dispatchers.IO) {
                at.example.einkauf.data.events.EventStream(b.api).events().collect { e ->
                    if (e is at.example.einkauf.data.events.ServerEvent.Connected) {
                        val start = System.nanoTime()
                        a.scans.add(PendingScan(UUID.randomUUID().toString(), "2098765000005", "add", 1, Instant.now().toString(), null))
                        a.engine.flushScans()
                        received.complete(start)
                    }
                    if (e is at.example.einkauf.data.events.ServerEvent.ItemUpserted && e.payload.item.ean == "2098765000005") {
                        val ms = (System.nanoTime() - received.await()) / 1_000_000
                        println("SSE latency scan -> device B: $ms ms")
                        assertTrue("under 2 s (SPEC Phase 4)", ms < 2000)
                        throw kotlinx.coroutines.CancellationException("done")
                    }
                }
            }
            kotlinx.coroutines.withTimeout(10_000) { job.join() }
            assertTrue(received.isCompleted)

            // Delta pull on device B sees the change.
            assertEquals(SyncOutcome.Done, b.engine.pull(listId))
            assertEquals(ItemStatus.CHECKED, b.items.get(item.id)!!.status)
        } finally {
            a.api.me.deleteAccount()
        }
    }
}
