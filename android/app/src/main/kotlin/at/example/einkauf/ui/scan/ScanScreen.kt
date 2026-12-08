package at.example.einkauf.ui.scan

import android.Manifest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import at.example.einkauf.R

@Composable
fun ScanScreen(viewModel: ScanViewModel, sources: BarcodeSourceFactory, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            !sources.needsCameraPermission ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    // The permission may have been granted in the system settings meanwhile.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (!granted && ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) granted = true
    }
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        asked = true
    }
    var manualOpen by rememberSaveable { mutableStateOf(false) }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        when {
            granted && !state.controls.cameraUnavailable -> {
                sources.Viewfinder(
                    target = ScanTarget.PRODUCTS,
                    torch = state.controls.torch,
                    onTorchAvailable = viewModel::torchAvailable,
                    onDetected = viewModel::onDetected,
                    onUnavailable = viewModel::cameraUnavailable,
                    modifier = Modifier.fillMaxSize(),
                )
                FocusFrame()
            }
            granted -> CenterMessage(stringResource(R.string.scan_camera_unavailable))
            else -> CameraPermission(
                denied = asked,
                onAllow = { launcher.launch(Manifest.permission.CAMERA) },
                onOpenSettings = {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                    )
                },
            )
        }

        TopControls(state, viewModel, Modifier.align(Alignment.TopCenter))

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp)) {
            AnimatedVisibility(visible = state.banner != null) {
                state.banner?.let { ScanBanner(it, onUndo = viewModel::undo) }
            }
            Spacer(Modifier.height(12.dp))
            BottomControls(state.controls, viewModel, onManual = { manualOpen = true })
        }
    }

    if (manualOpen) {
        ManualEntryDialog(
            invalid = state.controls.manualError,
            onChange = viewModel::clearManualError,
            onSubmit = { if (viewModel.onManualEntry(it)) manualOpen = false },
            onDismiss = {
                viewModel.clearManualError()
                manualOpen = false
            },
        )
    }
}

@Composable
private fun TopControls(state: ScanUiState, viewModel: ScanViewModel, modifier: Modifier) {
    var listMenu by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val current = state.lists.firstOrNull { it.id == state.selectedListId }
        Box {
            FilledTonalButton(onClick = { listMenu = true }, enabled = state.lists.size > 1) {
                Text(stringResource(R.string.scan_list, current?.name ?: "…"), maxLines = 1)
            }
            DropdownMenu(expanded = listMenu, onDismissRequest = { listMenu = false }) {
                state.lists.forEach { option ->
                    DropdownMenuItem(text = { Text(option.name) }, onClick = {
                        viewModel.selectList(option.id)
                        listMenu = false
                    })
                }
            }
        }
        if (state.controls.torchAvailable) {
            val label = stringResource(if (state.controls.torch) R.string.scan_torch_off else R.string.scan_torch_on)
            FilledTonalIconButton(onClick = viewModel::toggleTorch, modifier = Modifier.size(48.dp).semantics { contentDescription = label }) {
                Icon(painterResource(if (state.controls.torch) R.drawable.ic_torch_on else R.drawable.ic_torch_off), contentDescription = null)
            }
        }
    }
    if (state.pendingCount > 0) {
        Text(
            stringResource(R.string.pending_scans, state.pendingCount),
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = 64.dp, start = 16.dp),
        )
    }
}

@Composable
private fun BottomControls(controls: ScanControls, viewModel: ScanViewModel, onManual: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, tonalElevation = 3.dp) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = controls.addMode,
                    onClick = { viewModel.setAddMode(true) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text(stringResource(R.string.scan_mode_add)) }
                SegmentedButton(
                    selected = !controls.addMode,
                    onClick = { viewModel.setAddMode(false) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text(stringResource(R.string.scan_mode_remove)) }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val less = stringResource(R.string.scan_quantity_less)
                    val more = stringResource(R.string.scan_quantity_more)
                    IconButton(
                        onClick = { viewModel.setQuantity(controls.quantity - 1) },
                        enabled = controls.quantity > 1,
                        modifier = Modifier.size(48.dp).semantics { contentDescription = less },
                    ) { Text("−", style = MaterialTheme.typography.headlineSmall) }
                    Text(
                        stringResource(R.string.scan_quantity, controls.quantity),
                        modifier = Modifier.widthIn(min = 88.dp).testTag("scan_quantity"),
                        textAlign = TextAlign.Center,
                    )
                    IconButton(
                        onClick = { viewModel.setQuantity(controls.quantity + 1) },
                        modifier = Modifier.size(48.dp).semantics { contentDescription = more },
                    ) { Text("+", style = MaterialTheme.typography.headlineSmall) }
                }
                TextButton(onClick = onManual, modifier = Modifier.testTag("scan_manual")) {
                    Text(stringResource(R.string.scan_manual))
                }
            }
        }
    }
}

@Composable
fun ScanBanner(banner: Banner, onUndo: () -> Unit) {
    val text = when (val c = banner.content) {
        is BannerContent.Added -> stringResource(R.string.banner_added, c.name, c.quantity)
        is BannerContent.Unknown -> stringResource(R.string.banner_unknown, c.quantity)
        is BannerContent.Removed -> stringResource(R.string.banner_removed, c.name)
        is BannerContent.NotOnList -> stringResource(R.string.banner_not_on_list, c.name)
        BannerContent.SavedOffline -> stringResource(R.string.banner_saved_offline)
        BannerContent.Undone -> stringResource(R.string.banner_undone)
        BannerContent.UndoExpired -> stringResource(R.string.banner_undo_expired)
    }
    Surface(
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("scan_banner")
            // Announced by TalkBack in addition to the visual banner (SPEC §7).
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, modifier = Modifier.weight(1f).padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
            if (banner.undoable) {
                TextButton(
                    onClick = onUndo,
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inversePrimary),
                    modifier = Modifier.testTag("scan_undo"),
                ) { Text(stringResource(R.string.banner_undo)) }
            }
        }
    }
}

@Composable
private fun FocusFrame() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxWidth(0.8f).height(180.dp)) {
            drawRoundRect(
                color = Color.White,
                topLeft = Offset.Zero,
                size = Size(size.width, size.height),
                cornerRadius = CornerRadius(24f, 24f),
                style = Stroke(width = 6f),
            )
        }
        Text(
            stringResource(R.string.scan_frame_hint),
            color = Color.White,
            modifier = Modifier.padding(top = 240.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun CenterMessage(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, color = Color.White, textAlign = TextAlign.Center)
    }
}

@Composable
private fun CameraPermission(denied: Boolean, onAllow: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.camera_permission_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(if (denied) R.string.camera_permission_denied else R.string.camera_permission_text),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
        )
        Spacer(Modifier.height(24.dp))
        if (denied) {
            Button(onClick = onOpenSettings) { Text(stringResource(R.string.open_system_settings)) }
        } else {
            Button(onClick = onAllow, modifier = Modifier.testTag("camera_allow")) { Text(stringResource(R.string.camera_permission_allow)) }
        }
    }
}

@Composable
private fun ManualEntryDialog(invalid: Boolean, onChange: () -> Unit, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.scan_manual)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it.filter(Char::isDigit).take(14)
                    onChange()
                },
                label = { Text(stringResource(R.string.scan_manual_hint)) },
                isError = invalid,
                supportingText = { if (invalid) Text(stringResource(R.string.scan_manual_invalid)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                keyboardActions = KeyboardActions(onDone = { onSubmit(text) }),
                modifier = Modifier.testTag("scan_manual_field"),
            )
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(text) }, modifier = Modifier.testTag("scan_manual_submit")) {
                Text(stringResource(R.string.list_add_submit))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
