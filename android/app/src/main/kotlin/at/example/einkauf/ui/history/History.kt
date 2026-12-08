package at.example.einkauf.ui.history

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import at.example.einkauf.R
import at.example.einkauf.api.models.ScanHistoryEntry
import at.example.einkauf.api.models.ScanStatus
import at.example.einkauf.data.repo.ScanRepository
import at.example.einkauf.data.repo.UndoOutcome
import at.example.einkauf.ui.components.messageRes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

data class HistoryUiState(
    val entries: List<ScanHistoryEntry> = emptyList(),
    val loading: Boolean = false,
    val error: Int? = null,
    val now: Instant = Instant.now(),
)

@HiltViewModel
class HistoryViewModel @Inject constructor(private val scans: ScanRepository) : ViewModel() {
    private val _state = MutableStateFlow(HistoryUiState())
    val state: StateFlow<HistoryUiState> = _state

    fun load() = viewModelScope.launch {
        _state.value = _state.value.copy(loading = true, error = null)
        _state.value = try {
            HistoryUiState(scans.history(), now = Instant.now())
        } catch (e: Exception) {
            _state.value.copy(loading = false, error = e.messageRes())
        }
    }

    fun undo(entry: ScanHistoryEntry) = viewModelScope.launch {
        try {
            if (scans.undo(entry.clientEventId.toString()) == UndoOutcome.Expired) {
                _state.value = _state.value.copy(error = R.string.banner_undo_expired)
            }
        } catch (e: Exception) {
            _state.value = _state.value.copy(error = e.messageRes())
        }
        load()
    }
}

/** Undo is offered while the server still allows it (`undoable_until`). */
fun ScanHistoryEntry.canUndo(now: Instant): Boolean =
    undoneAt == null && undoableUntil?.let { runCatching { Instant.parse(it) }.getOrNull() }?.isAfter(now) == true

private fun ScanStatus.label(): Int = when (this) {
    ScanStatus.ADDED -> R.string.history_status_added
    ScanStatus.INCREMENTED -> R.string.history_status_incremented
    ScanStatus.REMOVED -> R.string.history_status_removed
    ScanStatus.DECREMENTED -> R.string.history_status_decremented
    ScanStatus.NOT_ON_LIST -> R.string.history_status_not_on_list
    ScanStatus.INVALID -> R.string.history_status_invalid
    ScanStatus.DUPLICATE -> R.string.history_status_duplicate
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(viewModel: HistoryViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.load() }
    val time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())
    PullToRefreshBox(isRefreshing = state.loading, onRefresh = { viewModel.load() }, modifier = modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            state.error?.let { item { Text(stringResource(it), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) } }
            if (!state.loading && state.entries.isEmpty()) {
                item { Text(stringResource(R.string.history_empty), modifier = Modifier.padding(16.dp)) }
            }
            items(state.entries, key = { it.id }) { e ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.name ?: e.ean, style = MaterialTheme.typography.bodyLarge)
                        val status = if (e.undoneAt != null) stringResource(R.string.history_undone) else stringResource(e.status.label())
                        val at = runCatching { time.format(Instant.parse(e.scannedAt)) }.getOrDefault(e.scannedAt)
                        Text(
                            stringResource(R.string.history_entry, e.userName, status, at),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (e.canUndo(state.now)) {
                        TextButton(onClick = { viewModel.undo(e) }) { Text(stringResource(R.string.banner_undo)) }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
