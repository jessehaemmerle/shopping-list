package at.example.einkauf.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import at.example.einkauf.core.ItemStatus
import at.example.einkauf.core.Category
import at.example.einkauf.data.api.ApiFactory
import at.example.einkauf.data.prefs.SecretCipher
import at.example.einkauf.data.prefs.SessionStore
import at.example.einkauf.data.repo.ListRepository
import at.example.einkauf.data.repo.ScanRepository
import at.example.einkauf.data.repo.UndoOutcome
import at.example.einkauf.data.sync.CachedItem
import at.example.einkauf.data.sync.SyncCoordinator
import at.example.einkauf.data.sync.SyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SessionAndRepositoryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir: File = Files.createTempDirectory("einkauf-test").toFile()

    /** Reversible fake: proves the store only ever writes the cipher output. */
    private object RotCipher : SecretCipher {
        override fun encrypt(plain: String) = "enc:" + plain.reversed()
        override fun decrypt(encoded: String) = encoded.removePrefix("enc:").reversed().takeIf { encoded.startsWith("enc:") }
    }

    private fun newStore(): SessionStore {
        val ds = PreferenceDataStoreFactory.createWithPath(scope = scope) { File(dir, "session.preferences_pb").toOkioPath() }
        return SessionStore(ds, RotCipher, scope)
    }

    @After
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun tokenIsStoredEncryptedOnly() = runBlocking {
        val store = newStore()
        store.signedIn("secret-token-123", "u1", "Anna", "h1")
        assertEquals("secret-token-123", store.token())
        val raw = File(dir, "session.preferences_pb").readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("plain token must not be on disk", raw.contains("secret-token-123"))
        assertTrue(raw.contains("enc:" + "secret-token-123".reversed()))
        store.set("list-1", "v1.5.1")
        store.setHousehold("h2")
        assertNull("changing the household drops sync cursors", store.get("list-1"))
        store.clear()
        assertNull(store.token())
    }

    @Test
    fun undoOfUnsentScanStaysLocal() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = ApiFactory(server.url("/").toString(), newStore(), "test")
            val scans = FakeScanStore()
            val engine = SyncEngine(api, scans, FakeChangeStore(), FakeItemCache(), FakeProductCache(), FakeCursorStore())
            var scheduled = 0
            val coordinator = SyncCoordinator(engine, { scheduled++ }, scope)
            val repo = ScanRepository(api, scans, FakeProductCache(), engine, coordinator, FakeItemCache(), FakeChangeStore())
            // Server down: the scan stays queued.
            server.close()
            val local = repo.submit("4012345678901", add = true, quantity = 2, listId = null)
            assertEquals(UndoOutcome.Undone, repo.undo(local.clientEventId))
            assertTrue(scans.all().isEmpty())
        }
    }

    @Test
    fun undoAfterWindowIsReportedAsExpired() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(409).body("""{"error":{"code":"undo_expired","message":"x"}}""").build())
            server.start()
            val api = ApiFactory(server.url("/").toString(), newStore(), "test")
            val engine = SyncEngine(api, FakeScanStore(), FakeChangeStore(), FakeItemCache(), FakeProductCache(), FakeCursorStore())
            val repo = ScanRepository(api, FakeScanStore(), FakeProductCache(), engine, SyncCoordinator(engine, {}, scope), FakeItemCache(), FakeChangeStore())
            assertEquals(UndoOutcome.Expired, repo.undo("0193a5a0-0000-7000-8000-000000000001"))
        }
    }

    @Test
    fun checkingOffOfflineIsOptimisticAndQueued() = runBlocking {
        val items = FakeItemCache()
        val changes = FakeChangeStore()
        val item = CachedItem("0193a5a0-0000-7000-8000-0000000000a1", "0193a5a0-0000-7000-8000-0000000000b1", null, "Brot", 1, Category.BROT_BACKWAREN, ItemStatus.OPEN, null, 4, false, null)
        items.upsert(listOf(item))
        val store = newStore()
        val api = ApiFactory("http://127.0.0.1:9/", store, "test") // nothing listens on port 9
        val engine = SyncEngine(api, FakeScanStore(), changes, items, FakeProductCache(), FakeCursorStore())
        var scheduled = 0
        val coordinator = SyncCoordinator(engine, { scheduled++ }, scope)
        val repo = ListRepository(api, store, items, changes, coordinator)
        repo.setStatus(item, ItemStatus.CHECKED)
        assertEquals(ItemStatus.CHECKED, items.get("0193a5a0-0000-7000-8000-0000000000a1")!!.status)
        assertEquals(1, changes.all().size)
        assertEquals(4, changes.all().single().baseVersion)
        // The coordinator falls back to the background scheduler.
        repeat(50) { if (scheduled == 0) Thread.sleep(50) }
        assertEquals(1, scheduled)
    }

    @Test
    fun listsFallBackToTheLastKnownOnesOnAnyServerError() = runBlocking {
        MockWebServer().use { server ->
            val lists = """{"lists":[{"id":"0193a5a0-0000-7000-8000-0000000000b1","name":"Einkauf","is_default":true,"position":0,"open_count":2}]}"""
            server.enqueue(MockResponse.Builder().code(200).addHeader("content-type", "application/json").body(lists).build())
            server.enqueue(MockResponse.Builder().code(503).build())
            server.enqueue(MockResponse.Builder().code(404).addHeader("content-type", "application/json").body("""{"error":{"code":"no_household","message":"x"}}""").build())
            server.start()
            val store = newStore()
            val api = ApiFactory(server.url("/").toString(), store, "test")
            val items = FakeItemCache()
            val changes = FakeChangeStore()
            val engine = SyncEngine(api, FakeScanStore(), changes, items, FakeProductCache(), FakeCursorStore())
            val repo = ListRepository(api, store, items, changes, SyncCoordinator(engine, {}, scope))
            assertEquals(1, repo.refreshLists().size)
            // A deploy (503) or a stale household (404) must not crash the caller.
            assertEquals("Einkauf", repo.refreshLists().single().name)
            assertEquals("Einkauf", repo.refreshLists().single().name)
            repo.reset()
            assertTrue(repo.lists.value.isEmpty())
            store.setHousehold("other")
            assertNull("lists of the old household are not a fallback any more", store.cachedLists())
        }
    }

    @Test
    fun aLate401ForAnOldTokenDoesNotSignOutTheNewSession() = runBlocking {
        val store = newStore()
        store.signedIn("old-token", "u1", "Anna", "h1")
        store.signedIn("new-token", "u1", "Anna", "h1")
        store.onUnauthorized("old-token")
        assertEquals("new-token", store.token())
        store.onUnauthorized("new-token")
        assertNull(store.token())
    }
}
