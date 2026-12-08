package at.example.einkauf.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import at.example.einkauf.BuildConfig
import at.example.einkauf.R
import at.example.einkauf.api.models.Household
import at.example.einkauf.api.models.Invite
import at.example.einkauf.api.models.Role
import at.example.einkauf.api.models.SessionInfo
import at.example.einkauf.data.repo.AccountRepository
import at.example.einkauf.data.repo.HouseholdRepository
import at.example.einkauf.data.repo.ListRepository
import at.example.einkauf.ui.components.QrCode
import at.example.einkauf.ui.components.messageRes
import at.example.einkauf.ui.scan.ListOption
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

data class SettingsData(
    val household: Household? = null,
    val invite: Invite? = null,
    val sessions: List<SessionInfo> = emptyList(),
    val error: Int? = null,
)

data class SettingsUiState(val data: SettingsData = SettingsData(), val lists: List<ListOption> = emptyList())

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val accounts: AccountRepository,
    private val households: HouseholdRepository,
    private val listRepo: ListRepository,
) : ViewModel() {
    private val data = MutableStateFlow(SettingsData())

    val state: StateFlow<SettingsUiState> = combine(data, listRepo.lists) { d, l ->
        SettingsUiState(d, l.map { ListOption(it.id.toString(), it.name, it.isDefault) })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun load() = run {
        data.value = data.value.copy(error = null)
        data.value = data.value.copy(household = households.current(), sessions = accounts.sessions())
        listRepo.refreshLists()
    }

    fun invite() = run { data.value = data.value.copy(invite = households.invite()) }
    fun revoke(id: String) = run {
        accounts.revokeSession(id)
        data.value = data.value.copy(sessions = accounts.sessions())
    }
    fun createList(name: String) = run { listRepo.createList(name) }
    fun renameList(id: String, name: String) = run { listRepo.renameList(id, name) }
    fun makeDefault(id: String) = run { listRepo.makeDefault(id) }
    fun deleteList(id: String) = run { listRepo.deleteList(id) }

    /** These end the session or membership; the app root reacts to the session change. */
    fun signOut() = run { accounts.signOut() }
    fun leave() = run { households.leave() }
    fun deleteAccount() = run { accounts.deleteAccount() }

    private fun run(block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            data.value = data.value.copy(error = e.messageRes())
        }
    }
}

@Composable
fun SettingsScreen(viewModel: SettingsViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirm by remember { mutableStateOf<ConfirmAction?>(null) }
    var listDialog by remember { mutableStateOf<ListDialog?>(null) }
    LaunchedEffect(Unit) { viewModel.load() }
    val date = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault())
    fun fmt(iso: String?) = iso?.let { runCatching { date.format(Instant.parse(it)) }.getOrDefault(it) }.orEmpty()

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.data.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }

        Header(stringResource(R.string.settings_household))
        state.data.household?.let { h ->
            Text(h.name, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.settings_members), style = MaterialTheme.typography.labelLarge)
            h.members.forEach { m ->
                Text(m.name + if (m.role == Role.OWNER) " · " + stringResource(R.string.settings_owner) else "")
            }
        }
        Button(onClick = viewModel::invite) { Text(stringResource(R.string.settings_invite)) }
        state.data.invite?.let { invite ->
            Text(stringResource(R.string.settings_invite_text, invite.code.chunked(4).joinToString("-"), fmt(invite.expiresAt)))
            QrCode(invite.url.toString(), contentDescription = stringResource(R.string.settings_invite_qr), modifier = Modifier.align(Alignment.CenterHorizontally))
            OutlinedButton(onClick = {
                val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, invite.url.toString())
                context.startActivity(Intent.createChooser(share, null))
            }) { Text(stringResource(R.string.settings_invite_share)) }
        }
        HorizontalDivider()

        Header(stringResource(R.string.settings_lists))
        state.lists.forEach { list ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    list.name + if (list.isDefault) " · " + stringResource(R.string.settings_list_default) else "",
                    modifier = Modifier.weight(1f).clickable { listDialog = ListDialog.Rename(list) }.padding(vertical = 12.dp),
                )
                if (!list.isDefault) {
                    TextButton(onClick = { viewModel.makeDefault(list.id) }) { Text(stringResource(R.string.settings_list_make_default)) }
                    TextButton(onClick = { confirm = ConfirmAction.DeleteList(list) }) { Text(stringResource(R.string.action_delete)) }
                }
            }
        }
        OutlinedButton(onClick = { listDialog = ListDialog.Create }) { Text(stringResource(R.string.settings_list_new)) }
        HorizontalDivider()

        Header(stringResource(R.string.settings_sessions))
        state.data.sessions.forEach { s ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.deviceName ?: s.platform.value)
                    Text(
                        if (s.current) stringResource(R.string.settings_session_current) else fmt(s.lastUsedAt ?: s.createdAt),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (!s.current) TextButton(onClick = { viewModel.revoke(s.id.toString()) }) { Text(stringResource(R.string.settings_session_revoke)) }
            }
        }
        HorizontalDivider()

        Header(stringResource(R.string.settings_data_source))
        Text(stringResource(R.string.settings_data_source_text), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.API_URL.trimEnd('/') + "/datenschutz")))
        }) { Text(stringResource(R.string.settings_privacy)) }
        HorizontalDivider()

        OutlinedButton(onClick = viewModel::signOut, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.settings_sign_out)) }
        OutlinedButton(onClick = { confirm = ConfirmAction.Leave }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.settings_leave)) }
        Button(
            onClick = { confirm = ConfirmAction.DeleteAccount },
            modifier = Modifier.fillMaxWidth(),
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
        ) { Text(stringResource(R.string.settings_delete_account)) }
    }

    confirm?.let { action ->
        val text = when (action) {
            ConfirmAction.Leave -> stringResource(R.string.settings_leave_confirm)
            ConfirmAction.DeleteAccount -> stringResource(R.string.settings_delete_account_confirm)
            is ConfirmAction.DeleteList -> stringResource(R.string.list_item_delete, action.list.name)
        }
        AlertDialog(
            onDismissRequest = { confirm = null },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = {
                    when (action) {
                        ConfirmAction.Leave -> viewModel.leave()
                        ConfirmAction.DeleteAccount -> viewModel.deleteAccount()
                        is ConfirmAction.DeleteList -> viewModel.deleteList(action.list.id)
                    }
                    confirm = null
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    listDialog?.let { dialog ->
        var name by rememberSaveable { mutableStateOf((dialog as? ListDialog.Rename)?.list?.name.orEmpty()) }
        AlertDialog(
            onDismissRequest = { listDialog = null },
            title = { Text(stringResource(if (dialog is ListDialog.Rename) R.string.action_rename else R.string.settings_list_new)) },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(100) }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    when (dialog) {
                        ListDialog.Create -> viewModel.createList(name)
                        is ListDialog.Rename -> viewModel.renameList(dialog.list.id, name)
                    }
                    listDialog = null
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { listDialog = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

private sealed interface ConfirmAction {
    data object Leave : ConfirmAction
    data object DeleteAccount : ConfirmAction
    data class DeleteList(val list: ListOption) : ConfirmAction
}

private sealed interface ListDialog {
    data object Create : ListDialog
    data class Rename(val list: ListOption) : ListDialog
}

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.semantics { heading() })
}
