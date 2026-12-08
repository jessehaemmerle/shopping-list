package at.example.einkauf.ui.list

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import at.example.einkauf.R
import at.example.einkauf.core.Category
import at.example.einkauf.core.ItemStatus
import at.example.einkauf.data.sync.CachedItem
import at.example.einkauf.ui.components.label
import at.example.einkauf.ui.components.messageRes
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListScreen(viewModel: ListViewModel, onUnknownProducts: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    var shoppingMode by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CachedItem?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    // SSE only while the list is on screen and the app is in the foreground.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.live().collect { } }
    }
    LaunchedEffect(Unit) {
        viewModel.errors.collect { e ->
            val res = if (e is DeleteNeedsNetwork) R.string.list_delete_needs_network else e.messageRes()
            snackbar.showSnackbar(context.getString(res))
        }
    }

    if (shoppingMode) {
        ShoppingMode(state, onToggle = viewModel::toggle, onExit = { shoppingMode = false }, modifier = modifier)
        return
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { ListPicker(state, viewModel::select) },
                actions = {
                    TextButton(onClick = { shoppingMode = true }, modifier = Modifier.testTag("shopping_mode")) {
                        Text(stringResource(R.string.list_shopping_mode))
                    }
                    var menu by remember { mutableStateOf(false) }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = null) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.list_clear_checked)) }, onClick = {
                            menu = false
                            viewModel.clearChecked()
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.list_unknown_products)) }, onClick = {
                            menu = false
                            onUnknownProducts()
                        })
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { adding = true },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.list_add)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = viewModel::refresh, modifier = Modifier.padding(padding).fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().testTag("list_items")) {
                if (state.offline) {
                    item { Notice(stringResource(R.string.list_offline)) }
                }
                if (state.open.isEmpty() && state.checked.isEmpty()) {
                    item { Notice(stringResource(R.string.list_empty)) }
                }
                state.open.forEach { group ->
                    item(key = "h-${group.category}") { SectionHeader(stringResource(group.category.label())) }
                    items(group.items, key = { it.id }) { item ->
                        ItemRow(item, onToggle = { viewModel.toggle(item) }, onDelete = { viewModel.delete(item) }, onEdit = { editing = item })
                    }
                }
                if (state.checked.isNotEmpty()) {
                    item(key = "h-checked") { SectionHeader(stringResource(R.string.list_checked)) }
                    items(state.checked, key = { it.id }) { item ->
                        ItemRow(item, onToggle = { viewModel.toggle(item) }, onDelete = { viewModel.delete(item) }, onEdit = { editing = item })
                    }
                }
                item { Spacer(Modifier.padding(48.dp)) }
            }
        }
    }

    if (adding) {
        AddItemDialog(
            suggestions = suggestions.map { it.name to Category.fromApi(it.category.value) },
            onQuery = viewModel::onQuery,
            onAdd = { name, quantity, category ->
                viewModel.add(name, quantity, category)
                adding = false
            },
            onDismiss = {
                viewModel.onQuery("")
                adding = false
            },
        )
    }
    editing?.let { item ->
        EditItemDialog(
            item = item,
            onSave = { name, quantity ->
                if (name != item.name) viewModel.rename(item, name)
                if (quantity != item.quantity) viewModel.setQuantity(item, quantity)
                editing = null
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun ListPicker(state: ListUiState, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = state.lists.firstOrNull { it.id == state.selectedListId }?.name ?: stringResource(R.string.tab_list)
    Box {
        TextButton(onClick = { open = true }, enabled = state.lists.size > 1) {
            Text(current, style = MaterialTheme.typography.titleLarge, maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            state.lists.forEach { option ->
                DropdownMenuItem(text = { Text(option.name) }, onClick = {
                    onSelect(option.id)
                    open = false
                })
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
private fun Notice(text: String) {
    Text(text, modifier = Modifier.fillMaxWidth().padding(16.dp), style = MaterialTheme.typography.bodyMedium)
}

/** Swipe right: check/uncheck, swipe left: delete. Both also as TalkBack actions. */
@Composable
private fun ItemRow(item: CachedItem, onToggle: () -> Unit, onDelete: () -> Unit, onEdit: () -> Unit) {
    var offset by remember { mutableFloatStateOf(0f) }
    val threshold = with(LocalDensity.current) { 96.dp.toPx() }
    val toggle by rememberUpdatedState(onToggle)
    val delete by rememberUpdatedState(onDelete)
    val checked = item.status == ItemStatus.CHECKED
    val toggleLabel = stringResource(if (checked) R.string.list_item_uncheck else R.string.list_item_check, item.name)
    val deleteLabel = stringResource(R.string.list_item_delete, item.name)
    val rowLabel = stringResource(R.string.list_item_quantity, item.name, item.quantity)

    Box(
        Modifier
            .fillMaxWidth()
            .background(if (offset > 0) MaterialTheme.colorScheme.primaryContainer else if (offset < 0) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface)
            .pointerInput(item.id) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        when {
                            offset > threshold -> toggle()
                            offset < -threshold -> delete()
                        }
                        offset = 0f
                    },
                    onDragCancel = { offset = 0f },
                ) { change, amount ->
                    change.consume()
                    offset += amount
                }
            }
            .semantics(mergeDescendants = true) {
                customActions = listOf(
                    CustomAccessibilityAction(toggleLabel) { toggle(); true },
                    CustomAccessibilityAction(deleteLabel) { delete(); true },
                )
            },
    ) {
        Surface(Modifier.offset { IntOffset(offset.roundToInt(), 0) }.fillMaxWidth()) {
            Row(
                Modifier
                    .clickable(onClickLabel = toggleLabel, onClick = onToggle)
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        item.name,
                        style = MaterialTheme.typography.bodyLarge,
                        textDecoration = if (checked) TextDecoration.LineThrough else null,
                        color = if (checked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { this.contentDescription = rowLabel },
                    )
                    if (item.needsName) {
                        Text(item.ean.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text("×${item.quantity}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onEdit) { Text(stringResource(R.string.action_rename)) }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun AddItemDialog(
    suggestions: List<Pair<String, Category>>,
    onQuery: (String) -> Unit,
    onAdd: (String, Int, Category?) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var quantity by rememberSaveable { mutableStateOf("1") }
    var category by remember { mutableStateOf<Category?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.list_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it.take(200)
                        category = null
                        onQuery(it)
                    },
                    label = { Text(stringResource(R.string.list_add_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("add_name"),
                )
                suggestions.take(5).forEach { (text, cat) ->
                    Text(
                        text,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                name = text
                                category = cat
                                onQuery("")
                            }
                            .heightIn(min = 48.dp)
                            .padding(vertical = 12.dp),
                    )
                }
                OutlinedTextField(
                    value = quantity,
                    onValueChange = { quantity = it.filter(Char::isDigit).take(3) },
                    label = { Text(stringResource(R.string.scan_quantity, quantity.toIntOrNull() ?: 1)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAdd(name, (quantity.toIntOrNull() ?: 1).coerceIn(1, 999), category) },
                enabled = name.isNotBlank(),
            ) { Text(stringResource(R.string.list_add_submit)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun EditItemDialog(item: CachedItem, onSave: (String, Int) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable(item.id) { mutableStateOf(item.name) }
    var quantity by rememberSaveable(item.id) { mutableStateOf(item.quantity.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.action_rename)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it.take(200) }, singleLine = true, label = { Text(stringResource(R.string.list_add_name)) })
                OutlinedTextField(
                    value = quantity,
                    onValueChange = { quantity = it.filter(Char::isDigit).take(3) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.scan_quantity, quantity.toIntOrNull() ?: item.quantity)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name.trim(), (quantity.toIntOrNull() ?: item.quantity).coerceIn(1, 999)) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
