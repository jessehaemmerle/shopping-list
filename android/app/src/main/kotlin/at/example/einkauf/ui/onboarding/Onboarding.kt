package at.example.einkauf.ui.onboarding

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import at.example.einkauf.R
import at.example.einkauf.data.api.ApiException
import at.example.einkauf.data.repo.AccountRepository
import at.example.einkauf.data.repo.HouseholdRepository
import at.example.einkauf.ui.components.messageRes
import at.example.einkauf.ui.scan.BarcodeSourceFactory
import at.example.einkauf.ui.scan.ScanTarget
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class OnboardingUiState(val busy: Boolean = false, val error: Int? = null)

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val accounts: AccountRepository,
    private val households: HouseholdRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(OnboardingUiState())
    val state: StateFlow<OnboardingUiState> = _state

    fun signIn(email: String, password: String, device: String) = run { accounts.signIn(email, password, device) }
    fun signUp(email: String, password: String, name: String, device: String) = run { accounts.signUp(email, password, name, device) }
    fun createHousehold(name: String) = run { households.create(name) }
    fun join(code: String) = run {
        try {
            households.join(inviteCodeFrom(code))
        } catch (e: ApiException) {
            if (e.status == 404) throw ApiException(400, "invalid_invite_code") else throw e
        }
    }

    private fun run(block: suspend () -> Unit) = viewModelScope.launch {
        _state.value = OnboardingUiState(busy = true)
        _state.value = try {
            block()
            OnboardingUiState()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            OnboardingUiState(error = e.messageRes())
        }
    }
}

@Composable
fun AuthScreen(viewModel: OnboardingViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var signUp by rememberSaveable { mutableStateOf(false) }
    var email by rememberSaveable { mutableStateOf("") }
    // Secure field: obscured, no copy, not kept in saved state.
    val passwordState = rememberTextFieldState()
    val password = passwordState.text.toString()
    var name by rememberSaveable { mutableStateOf("") }
    val device = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.displaySmall)
        Text(stringResource(R.string.onboarding_title), style = MaterialTheme.typography.titleMedium)
        if (signUp) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(100) },
                label = { Text(stringResource(R.string.field_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        OutlinedTextField(
            value = email,
            onValueChange = { email = it.trim() },
            label = { Text(stringResource(R.string.field_email)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth().testTag("email"),
        )
        OutlinedSecureTextField(
            state = passwordState,
            label = { Text(stringResource(R.string.field_password)) },
            supportingText = { if (signUp) Text(stringResource(R.string.field_password_hint)) },
            modifier = Modifier.fillMaxWidth().testTag("password"),
        )
        state.error?.let { ErrorText(stringResource(it)) }
        Button(
            onClick = { if (signUp) viewModel.signUp(email, password, name, device) else viewModel.signIn(email, password, device) },
            enabled = !state.busy && email.isNotBlank() && password.length >= (if (signUp) 8 else 1) && (!signUp || name.isNotBlank()),
            modifier = Modifier.fillMaxWidth().testTag("auth_submit"),
        ) {
            if (state.busy) CircularProgressIndicator(Modifier.height(20.dp)) else Text(stringResource(if (signUp) R.string.onboarding_sign_up else R.string.onboarding_sign_in))
        }
        TextButton(onClick = { signUp = !signUp }) {
            Text(stringResource(if (signUp) R.string.onboarding_switch_to_sign_in else R.string.onboarding_switch_to_sign_up))
        }
    }
}

@Composable
fun HouseholdScreen(viewModel: OnboardingViewModel, sources: BarcodeSourceFactory, initialCode: String?, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val defaultName = stringResource(R.string.household_name_default)
    var name by rememberSaveable { mutableStateOf(defaultName) }
    var code by rememberSaveable { mutableStateOf(initialCode.orEmpty()) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { scanning = it }

    LaunchedEffect(initialCode) { if (!initialCode.isNullOrBlank()) code = initialCode }

    if (scanning) {
        Box(modifier.fillMaxSize()) {
            sources.Viewfinder(
                target = ScanTarget.QR,
                torch = false,
                onTorchAvailable = {},
                onDetected = {
                    code = inviteCodeFrom(it.raw)
                    scanning = false
                },
                onUnavailable = { scanning = false },
                modifier = Modifier.fillMaxSize(),
            )
            Button(onClick = { scanning = false }, modifier = Modifier.padding(16.dp)) { Text(stringResource(R.string.action_cancel)) }
        }
        return
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.household_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.household_intro))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(100) },
            label = { Text(stringResource(R.string.household_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = { viewModel.createHousehold(name) }, enabled = !state.busy && name.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.household_create))
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.uppercase().take(12) },
            label = { Text(stringResource(R.string.household_join_code)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            modifier = Modifier.fillMaxWidth().testTag("invite_code"),
        )
        Button(onClick = { viewModel.join(code) }, enabled = !state.busy && code.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.household_join))
        }
        OutlinedButton(
            onClick = {
                if (!sources.needsCameraPermission || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    scanning = true
                } else {
                    permission.launch(Manifest.permission.CAMERA)
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.household_scan_qr)) }
        state.error?.let { ErrorText(stringResource(it)) }
    }
}

@Composable
private fun ErrorText(text: String) {
    Text(text, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
}
