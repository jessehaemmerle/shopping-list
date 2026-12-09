package at.example.einkauf

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.core.content.ContextCompat
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import at.example.einkauf.data.repo.PushRepository
import at.example.einkauf.push.PushRegistration
import at.example.einkauf.ui.AppViewModel
import at.example.einkauf.ui.RootState
import at.example.einkauf.ui.Tab
import at.example.einkauf.ui.history.HistoryScreen
import at.example.einkauf.ui.list.ListScreen
import at.example.einkauf.ui.list.UnknownProductsScreen
import at.example.einkauf.ui.onboarding.AuthScreen
import at.example.einkauf.ui.onboarding.HouseholdScreen
import at.example.einkauf.ui.parseDeepLink
import at.example.einkauf.ui.scan.BarcodeSourceFactory
import at.example.einkauf.ui.scan.ScanScreen
import at.example.einkauf.ui.settings.SettingsScreen
import at.example.einkauf.ui.theme.EinkaufTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var sources: BarcodeSourceFactory
    @Inject lateinit var push: PushRepository
    private val app: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only for a fresh start: after rotation the link was already handled.
        if (savedInstanceState == null) handle(intent)
        setContent {
            EinkaufTheme {
                EinkaufRoot(app, sources, onReady = {
                    lifecycleScope.launch { PushRegistration.register(applicationContext, push) }
                })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val data = intent?.data ?: return
        parseDeepLink(data.scheme, data.host, data.path)?.let(app::open)
    }
}

@Composable
fun EinkaufRoot(app: AppViewModel, sources: BarcodeSourceFactory, onReady: () -> Unit) {
    val root by app.root.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(Unit) { app.signedOut.collect { snackbar.showSnackbar(resources.getString(R.string.signed_out)) } }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        // consumeWindowInsets: the nested Scaffolds must not add the system bars a second time.
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            when (root) {
                RootState.LOADING -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                RootState.SIGNED_OUT -> AuthScreen(viewModel())
                RootState.NO_HOUSEHOLD -> {
                    val code by app.pendingJoinCode.collectAsStateWithLifecycle()
                    HouseholdScreen(viewModel(), sources, code)
                }
                RootState.READY -> {
                    LaunchedEffect(Unit) { onReady() }
                    NotificationPermissionPrompt()
                    MainTabs(app, sources)
                }
            }
        }
    }
}

@Composable
private fun MainTabs(app: AppViewModel, sources: BarcodeSourceFactory) {
    val tab by app.tab.collectAsStateWithLifecycle()
    var unknownOpen by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    val label = stringResource(
                        when (t) {
                            Tab.SCAN -> R.string.tab_scan
                            Tab.LIST -> R.string.tab_list
                            Tab.HISTORY -> R.string.tab_history
                            Tab.SETTINGS -> R.string.tab_settings
                        },
                    )
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { app.tab.value = t },
                        icon = {
                            when (t) {
                                Tab.SCAN -> Icon(painterResource(R.drawable.ic_tab_scan), contentDescription = null)
                                Tab.LIST -> Icon(Icons.AutoMirrored.Filled.List, contentDescription = null)
                                Tab.HISTORY -> Icon(Icons.Filled.DateRange, contentDescription = null)
                                Tab.SETTINGS -> Icon(Icons.Filled.Settings, contentDescription = null)
                            }
                        },
                        label = { Text(label) },
                        modifier = Modifier.testTag("tab_${t.name.lowercase()}"),
                    )
                }
            }
        },
    ) { padding ->
        val modifier = Modifier.padding(padding).consumeWindowInsets(padding)
        // Only the visible tab is composed: the camera stops when the scan tab is left (SPEC §7).
        when (tab) {
            Tab.SCAN -> ScanScreen(viewModel(), sources, modifier)
            Tab.LIST -> if (unknownOpen) {
                UnknownProductsScreen(viewModel(), onClose = { unknownOpen = false }, modifier = modifier)
            } else {
                ListScreen(viewModel(), onUnknownProducts = { unknownOpen = true }, modifier = modifier)
            }
            Tab.HISTORY -> HistoryScreen(viewModel(), modifier)
            Tab.SETTINGS -> SettingsScreen(viewModel(), modifier)
        }
    }
}

/**
 * Android 13+ shows push notifications only after POST_NOTIFICATIONS is
 * granted, and the system never asks on its own. Explained first (like the
 * camera), asked once.
 */
@Composable
private fun NotificationPermissionPrompt() {
    if (!BuildConfig.PUSH_ENABLED || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ui", Context.MODE_PRIVATE) }
    var show by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                !prefs.getBoolean(KEY_NOTIFICATIONS_ASKED, false),
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    if (!show) return
    fun done() {
        prefs.edit().putBoolean(KEY_NOTIFICATIONS_ASKED, true).apply()
        show = false
    }
    AlertDialog(
        onDismissRequest = { done() },
        title = { Text(stringResource(R.string.notifications_permission_title)) },
        text = { Text(stringResource(R.string.notifications_permission_text)) },
        confirmButton = {
            TextButton(onClick = {
                done()
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }) { Text(stringResource(R.string.notifications_permission_allow)) }
        },
        dismissButton = { TextButton(onClick = { done() }) { Text(stringResource(R.string.notifications_permission_later)) } },
        modifier = Modifier.testTag("notifications_prompt"),
    )
}

private const val KEY_NOTIFICATIONS_ASKED = "notifications_asked"
