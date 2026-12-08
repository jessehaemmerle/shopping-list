package at.example.einkauf.ui.scan

import android.annotation.SuppressLint
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import at.example.einkauf.core.BarcodeNormalizer
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * The scanner behind an interface (SPEC §9: tests never need the real
 * camera). The viewfinder only exists while it is composed, so the camera
 * runs only while the scan tab is visible (SPEC §7).
 */
interface BarcodeSourceFactory {
    /** The real camera needs the CAMERA permission; fakes in tests do not. */
    val needsCameraPermission: Boolean

    @Composable
    fun Viewfinder(
        target: ScanTarget,
        torch: Boolean,
        onTorchAvailable: (Boolean) -> Unit,
        onDetected: (DetectedBarcode) -> Unit,
        onUnavailable: () -> Unit,
        modifier: Modifier,
    )
}

/** CameraX ImageAnalysis + ML Kit, frames are analyzed in memory and never stored or sent. */
class CameraBarcodeSourceFactory : BarcodeSourceFactory {
    override val needsCameraPermission = true

    @Composable
    override fun Viewfinder(
        target: ScanTarget,
        torch: Boolean,
        onTorchAvailable: (Boolean) -> Unit,
        onDetected: (DetectedBarcode) -> Unit,
        onUnavailable: () -> Unit,
        modifier: Modifier,
    ) {
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        val detected by rememberUpdatedState(onDetected)
        val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
        var camera by remember { mutableStateOf<Camera?>(null) }
        val scope = rememberCoroutineScope()
        val unavailable by rememberUpdatedState(onUnavailable)
        val torchAvailable by rememberUpdatedState(onTorchAvailable)

        AndroidView(factory = { previewView }, modifier = modifier)

        DisposableEffect(lifecycleOwner, target) {
            val executor = Executors.newSingleThreadExecutor()
            val formats = when (target) {
                ScanTarget.PRODUCTS -> BarcodeScannerOptions.Builder()
                    .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E)
                    .build()
                ScanTarget.QR -> BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
            }
            val scanner = BarcodeScanning.getClient(formats)
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build(),
                )
                .build()
            analysis.setAnalyzer(executor, analyzer(scanner) { detected(it) })
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            var provider: ProcessCameraProvider? = null
            val job = scope.launch {
                try {
                    val p = ProcessCameraProvider.awaitInstance(context)
                    provider = p
                    p.unbindAll()
                    val cam = p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    camera = cam
                    torchAvailable(cam.cameraInfo.hasFlashUnit())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // No back camera, camera in use by another app, …
                    unavailable()
                }
            }
            onDispose {
                job.cancel()
                provider?.unbind(preview, analysis)
                camera = null
                scanner.close()
                executor.shutdown()
            }
        }

        LaunchedEffect(camera, torch) {
            camera?.takeIf { it.cameraInfo.hasFlashUnit() }?.cameraControl?.enableTorch(torch)
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun analyzer(
        scanner: com.google.mlkit.vision.barcode.BarcodeScanner,
        onDetected: (DetectedBarcode) -> Unit,
    ) = ImageAnalysis.Analyzer { proxy ->
        val media = proxy.image
        if (media == null) {
            proxy.close()
            return@Analyzer
        }
        val input = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
        scanner.process(input)
            .addOnSuccessListener { codes ->
                codes.firstNotNullOfOrNull { code -> code.rawValue?.let { DetectedBarcode(it, symbology(code.format)) } }?.let(onDetected)
            }
            .addOnCompleteListener { proxy.close() }
    }

    private fun symbology(format: Int): String? = when (format) {
        Barcode.FORMAT_EAN_13 -> BarcodeNormalizer.EAN13
        Barcode.FORMAT_EAN_8 -> BarcodeNormalizer.EAN8
        Barcode.FORMAT_UPC_A -> BarcodeNormalizer.UPCA
        Barcode.FORMAT_UPC_E -> BarcodeNormalizer.UPCE
        else -> null
    }
}
