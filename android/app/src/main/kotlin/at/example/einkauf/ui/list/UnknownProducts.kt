package at.example.einkauf.ui.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import at.example.einkauf.R
import at.example.einkauf.api.models.UnknownProduct
import at.example.einkauf.data.repo.ListRepository
import at.example.einkauf.data.repo.ProductRepository
import at.example.einkauf.ui.components.messageRes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class UnknownUiState(val products: List<UnknownProduct> = emptyList(), val loading: Boolean = true, val error: Int? = null)

@HiltViewModel
class UnknownProductsViewModel @Inject constructor(
    private val products: ProductRepository,
    private val lists: ListRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(UnknownUiState())
    val state: StateFlow<UnknownUiState> = _state

    fun load() = viewModelScope.launch {
        _state.value = try {
            UnknownUiState(products.unknown(), loading = false)
        } catch (e: Exception) {
            UnknownUiState(loading = false, error = e.messageRes())
        }
    }

    /** One name per EAN for the whole household (PUT /override); list items are renamed by the server. */
    fun name(ean: String, name: String) = viewModelScope.launch {
        try {
            products.name(ean, name, null)
            _state.value = _state.value.copy(products = _state.value.products.filterNot { it.ean == ean })
            lists.sync(lists.lists.value.map { it.id.toString() })
        } catch (e: Exception) {
            _state.value = _state.value.copy(error = e.messageRes())
        }
    }
}

@Composable
fun UnknownProductsScreen(viewModel: UnknownProductsViewModel, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(Unit) { viewModel.load() }
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.unknown_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) }
        }
        state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
        if (!state.loading && state.products.isEmpty()) {
            Text(stringResource(R.string.unknown_empty), modifier = Modifier.padding(16.dp))
        }
        LazyColumn {
            items(state.products, key = { it.ean }) { p ->
                var name by rememberSaveable(p.ean) { mutableStateOf("") }
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(p.ean + if (p.isInstore) " · " + stringResource(R.string.unknown_instore) else "", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it.take(200) },
                            label = { Text(stringResource(R.string.unknown_name_hint, p.ean)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { viewModel.name(p.ean, name) }, enabled = name.isNotBlank()) {
                            Text(stringResource(R.string.action_save))
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
