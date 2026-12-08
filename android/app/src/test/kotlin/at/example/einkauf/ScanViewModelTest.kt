package at.example.einkauf

import at.example.einkauf.testing.TestGraph
import at.example.einkauf.ui.scan.BannerContent
import at.example.einkauf.ui.scan.DetectedBarcode
import at.example.einkauf.ui.scan.ScanUiState
import at.example.einkauf.ui.scan.ScanViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.util.Collections

/** ScanViewModel against the real data layer and a fake server (SPEC §9: JUnit for ViewModels). */
@OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class)
class ScanViewModelTest {
    private lateinit var main: ExecutorCoroutineDispatcher
    private lateinit var server: MockWebServer
    private val scanned = Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var online = true

    private fun item(ean: String, name: String, quantity: Int, needsName: Boolean) = """
        {"id":"0193a5a0-0000-7000-8000-0000000000a1","list_id":"0193a5a0-0000-7000-8000-0000000000b1","ean":"$ean","name":"$name",
         "quantity":$quantity,"category":"milchprodukte","status":"open","checked_at":null,"added_by_user_id":null,"version":1,
         "needs_name":$needsName,"created_at":"2026-12-08T10:00:00.000Z","updated_at":"2026-12-08T10:00:00.000Z"}
    """.trimIndent()

    @Before
    fun setUp() {
        main = newSingleThreadContext("main")
        Dispatchers.setMain(main)
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!online) return MockResponse.Builder().code(503).build()
                val path = request.url.encodedPath
                return when {
                    path == "/v1/scans" -> {
                        val body = request.body!!.utf8()
                        val id = Regex("\"client_event_id\":\"([^\"]+)\"").find(body)!!.groupValues[1]
                        val ean = Regex("\"ean\":\"([^\"]+)\"").find(body)!!.groupValues[1]
                        scanned += ean
                        val unknown = ean.startsWith("20")
                        val item = item(ean, if (unknown) ean else "Berglandmilch Vollmilch 3,5 %", 2, unknown)
                        MockResponse.Builder().code(200).addHeader("content-type", "application/json")
                            .body("""{"results":[{"client_event_id":"$id","status":"incremented","item":$item,"product":null}]}""").build()
                    }
                    path.startsWith("/v1/scans/") && path.endsWith("/undo") -> MockResponse.Builder().code(200)
                        .addHeader("content-type", "application/json")
                        .body("""{"client_event_id":"${path.split('/')[3]}","item":null,"deleted_item_id":null}""").build()
                    path == "/v1/lists" -> MockResponse.Builder().code(200).addHeader("content-type", "application/json")
                        .body("""{"lists":[{"id":"0193a5a0-0000-7000-8000-0000000000b1","name":"Einkaufsliste","is_default":true,"position":0,"open_count":0}]}""").build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
        Dispatchers.resetMain()
        main.close()
    }

    private fun graph() = TestGraph(server.url("/").toString(), Files.createTempDirectory("vm").toFile())

    private suspend fun ScanViewModel.awaitState(predicate: (ScanUiState) -> Boolean): ScanUiState =
        withTimeout(5_000) { state.first(predicate) }

    @Test
    fun scanShowsServerNameAndMergedQuantityWithShortHaptic() = runBlocking {
        val g = graph()
        val vm = ScanViewModel(g.scanRepo, g.listRepo, g.session, g.feedback)
        val collector = launch(main) { vm.state.collect { } }
        launch(main) { vm.onDetected(DetectedBarcode("4012345678901", "ean13")) }
        val s = vm.awaitState { it.banner != null }
        assertEquals(BannerContent.Added("Berglandmilch Vollmilch 3,5 %", 2), s.banner!!.content)
        assertTrue(s.banner!!.undoable)
        assertEquals(listOf("success"), g.feedback.events)
        collector.cancel()
    }

    @Test
    fun invalidAndRepeatedCodesAreFiltered() = runBlocking {
        val g = graph()
        val vm = ScanViewModel(g.scanRepo, g.listRepo, g.session, g.feedback)
        launch(main) {
            vm.onDetected(DetectedBarcode("4012345678902", "ean13")) // wrong check digit
            vm.onDetected(DetectedBarcode("4012345678901", "ean13"))
            vm.onDetected(DetectedBarcode("4012345678901", "ean13")) // same code within 2 s
        }.join()
        withTimeout(5_000) { while (g.feedback.events.isEmpty()) kotlinx.coroutines.delay(20) }
        kotlinx.coroutines.delay(300)
        assertEquals(listOf("4012345678901"), scanned)
        assertEquals("invalid codes give no haptic", listOf("success"), g.feedback.events)
    }

    @Test
    fun unknownProductVibratesTwice() = runBlocking {
        val g = graph()
        val vm = ScanViewModel(g.scanRepo, g.listRepo, g.session, g.feedback)
        val collector = launch(main) { vm.state.collect { } }
        launch(main) { vm.onDetected(DetectedBarcode("2012345000001", "ean13")) }
        val s = vm.awaitState { it.banner != null }
        assertEquals(BannerContent.Unknown(2), s.banner!!.content)
        assertEquals(listOf("unknown"), g.feedback.events)
        collector.cancel()
    }

    @Test
    fun offlineScanIsSavedAndUndoneLocally() = runBlocking {
        online = false
        val g = graph()
        val vm = ScanViewModel(g.scanRepo, g.listRepo, g.session, g.feedback)
        val collector = launch(main) { vm.state.collect { } }
        launch(main) { vm.onManualEntry("4012345678901") }
        val s = vm.awaitState { it.banner != null }
        assertEquals(BannerContent.SavedOffline, s.banner!!.content)
        assertEquals(1, g.scans.all().size)
        launch(main) { vm.undo() }
        vm.awaitState { it.banner?.content == BannerContent.Undone }
        assertTrue("undo removes the queued scan", g.scans.all().isEmpty())
        collector.cancel()
    }

    @Test
    fun manualEntryRejectsInvalidNumbers() = runBlocking {
        val g = graph()
        val vm = ScanViewModel(g.scanRepo, g.listRepo, g.session, g.feedback)
        val collector = launch(main) { vm.state.collect { } }
        var accepted = true
        launch(main) { accepted = vm.onManualEntry("12345") }.join()
        assertEquals(false, accepted)
        vm.awaitState { it.controls.manualError }
        collector.cancel()
    }

    @Test
    fun quantityStepperStaysWithinBounds() = runBlocking {
        val g = graph()
        val vm = ScanViewModel(g.scanRepo, g.listRepo, g.session, g.feedback)
        val collector = launch(main) { vm.state.collect { } }
        launch(main) {
            vm.setQuantity(0)
            vm.setQuantity(150)
        }.join()
        assertEquals(99, vm.awaitState { it.controls.quantity == 99 }.controls.quantity)
        collector.cancel()
    }
}
