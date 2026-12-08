package at.example.einkauf

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import at.example.einkauf.core.Category
import at.example.einkauf.data.sync.CachedProduct
import at.example.einkauf.testing.TestGraph
import at.example.einkauf.ui.scan.BarcodeSourceFactory
import at.example.einkauf.ui.scan.DetectedBarcode
import at.example.einkauf.ui.scan.ScanScreen
import at.example.einkauf.ui.scan.ScanTarget
import at.example.einkauf.ui.scan.ScanViewModel
import at.example.einkauf.ui.theme.EinkaufTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Fake analyzer (SPEC §9): emits codes instead of reading the camera. */
class FakeBarcodeSourceFactory : BarcodeSourceFactory {
    val codes = MutableSharedFlow<DetectedBarcode>(extraBufferCapacity = 8)
    override val needsCameraPermission = false

    @Composable
    override fun Viewfinder(
        target: ScanTarget,
        torch: Boolean,
        onTorchAvailable: (Boolean) -> Unit,
        onDetected: (DetectedBarcode) -> Unit,
        onUnavailable: () -> Unit,
        modifier: Modifier,
    ) {
        LaunchedEffect(Unit) { codes.collect { onDetected(it) } }
    }
}

@RunWith(AndroidJUnit4::class)
class ScanBannerUiTest {
    @get:Rule val compose = createComposeRule()

    /** Locale-independent: the emulator may run in German or English. */
    private fun text(id: Int, vararg args: Any): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun graph(): TestGraph {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Offline backend: the banner must come from the local product cache.
        return TestGraph("http://127.0.0.1:9/", context.cacheDir.resolve("ui-${System.nanoTime()}").apply { mkdirs() })
    }

    @Test
    fun scanShowsBannerWithUndo() {
        val g = graph()
        runBlocking { g.products.upsert(CachedProduct("4012345678901", "Vollmilch 3,5 %", Category.MILCHPRODUKTE, needsName = false, isInstore = false)) }
        val fake = FakeBarcodeSourceFactory()
        val vm = ScanViewModel(g.scanRepo, g.listRepo, g.session, g.feedback)
        compose.setContent { EinkaufTheme { ScanScreen(vm, fake) } }

        compose.waitForIdle()
        fake.codes.tryEmit(DetectedBarcode("4012345678901", "ean13"))

        compose.waitUntil(3_000) { compose.onAllNodesWithTagExists("scan_banner") }
        compose.onNodeWithText(text(R.string.banner_added, "Vollmilch 3,5 %", 1)).assertIsDisplayed()
        compose.onNodeWithTag("scan_undo").performClick()
        compose.waitUntil(3_000) { runBlocking { g.scans.all().isEmpty() } }
        compose.onNodeWithText(text(R.string.banner_undone)).assertIsDisplayed()
    }

    @Test
    fun unknownOfflineScanSaysSaved() {
        val g = graph()
        val fake = FakeBarcodeSourceFactory()
        val vm = ScanViewModel(g.scanRepo, g.listRepo, g.session, g.feedback)
        compose.setContent { EinkaufTheme { ScanScreen(vm, fake) } }
        compose.waitForIdle()
        fake.codes.tryEmit(DetectedBarcode("96385074", "ean8"))
        compose.waitUntil(5_000) { compose.onAllNodesWithTagExists("scan_banner") }
        compose.onNodeWithText(text(R.string.banner_saved_offline)).assertIsDisplayed()
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagExists(tag: String) =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
}
