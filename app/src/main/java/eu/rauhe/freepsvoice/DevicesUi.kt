package eu.rauhe.freepsvoice

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Device control panel: one compact tile per device, its actions as buttons inside. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesScreen(vm: AppViewModel, onDismiss: () -> Unit, onEdit: () -> Unit) {
    LaunchedEffect(Unit) { vm.refreshDevices() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Geräte") },
                navigationIcon = { BackButton(onDismiss) },
                actions = {
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Default.Edit, contentDescription = "Bearbeiten",
                            modifier = Modifier.size(32.dp))
                    }
                    IconButton(onClick = { vm.refreshDevices() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Aktualisieren",
                            modifier = Modifier.size(32.dp))
                    }
                },
            )
        },
    ) { pad ->
        Column(
            modifier = Modifier.fillMaxSize().padding(pad).padding(horizontal = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (vm.deviceError.isNotEmpty()) {
                Text(vm.deviceError, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium)
            }
            if (vm.deviceTiles.isEmpty() && vm.hiddenTiles.isEmpty() && !vm.deviceLoading) {
                Text("Keine Aktionen gewählt.", style = MaterialTheme.typography.titleMedium)
            } else {
                // Wall panel is landscape: two tile columns, portrait stacks them.
                val landscape = LocalConfiguration.current.orientation ==
                    Configuration.ORIENTATION_LANDSCAPE
                val tiles = vm.deviceTiles
                if (landscape && tiles.size > 1) {
                    val left = mutableListOf<Devices.Item>()
                    val right = mutableListOf<Devices.Item>()
                    var leftHeight = 0
                    var rightHeight = 0
                    // Greedy: each tile goes into the shorter column, so both end at a similar depth.
                    tiles.forEach { tile ->
                        val h = 1 + (tile.actions.size + 2) / 3
                        if (leftHeight <= rightHeight) {
                            left += tile; leftHeight += h
                        } else {
                            right += tile; rightHeight += h
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            left.forEach { DeviceTile(vm, it) }
                        }
                        Column(Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            right.forEach { DeviceTile(vm, it) }
                        }
                    }
                } else {
                    tiles.forEach { DeviceTile(vm, it) }
                }
                HiddenDevices(vm)
            }
        }
    }
}

/** Action picker: the sensor picker over the action universe. */
@Composable
fun ActionPickerScreen(vm: AppViewModel, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { vm.loadDeviceUniverse() }
    PickerScreen(
        title = "Aktionen",
        universe = vm.deviceUniverse,
        error = vm.deviceUniverseError,
        selected = vm.deviceActions,
        onSave = vm::saveDeviceActions,
        onDismiss = onDismiss,
    )
}

/** One device: its name, its action buttons side by side. ✕ hides the device. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceTile(vm: AppViewModel, tile: Devices.Item) {
    val colors = MaterialTheme.colorScheme
    // One status line per tile instead of one per button: that is what eats the space.
    val last = tile.actions.lastOrNull { vm.deviceResults.containsKey(Devices.key(tile.id, it)) }
        ?.let { vm.deviceResults[Devices.key(tile.id, it)] }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(colors.surfaceVariant.copy(alpha = 0.4f))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tile.alias, style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("✕", style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 4.dp)
                    .clickable(onClickLabel = "Ausblenden") { vm.setDeviceHidden(tile.id, true) }
                    .padding(6.dp))
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tile.actions.forEach { action ->
                ActionControl(
                    id = tile.id,
                    action = action,
                    schema = vm.deviceSchemas[tile.id]?.get(action)
                        ?: vm.deviceSchemas[tile.id]?.entries
                            ?.firstOrNull { it.key.equals(action, ignoreCase = true) }?.value,
                    onExecute = vm::executeOnDevice,
                )
            }
        }
        Result(last)
    }
}

/** The devices hidden with ✕, one chip each to show them again. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HiddenDevices(vm: AppViewModel) {
    if (vm.hiddenTiles.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Ausgeblendet (${vm.hiddenTiles.size})",
            style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            vm.hiddenTiles.forEach { tile ->
                AssistChip(
                    onClick = { vm.setDeviceHidden(tile.id, false) },
                    label = { Text(tile.alias) },
                    trailingIcon = { Text("+", modifier = Modifier.padding(start = 4.dp)) },
                )
            }
        }
    }
}

/** One button per action; the value is asked in a dialog. */
@Composable
fun ActionControl(
    id: String,
    action: String,
    schema: ActionSchema?,
    onExecute: (String, String, String?) -> Unit,
) {
    var showDialog by remember { mutableStateOf(false) }
    val param = schema?.param
    FilledTonalButton(
        onClick = { if (param == null) onExecute(id, action, null) else showDialog = true },
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) { Text(if (param == null) action else "$action …") }
    if (showDialog && param != null) {
        ActionDialog(action, param, onDismiss = { showDialog = false }, onExecute = {
            onExecute(id, action, it)
            showDialog = false
        })
    }
}

/** Ask the value of one action: option chips fire directly, the text field needs the button. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActionDialog(
    action: String,
    param: ParamSchema,
    onDismiss: () -> Unit,
    onExecute: (String) -> Unit,
) {
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(action) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (param.doc.isNotEmpty()) {
                    Text(param.doc, style = MaterialTheme.typography.bodySmall)
                }
                if (param.values.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        param.values.keys.sorted().forEach { label ->
                            FilterChip(
                                selected = value == label,
                                onClick = { onExecute(label) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text(if (param.values.isNotEmpty()) "oder ${param.type}" else param.type) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (param.isNumber) KeyboardType.Number else KeyboardType.Text,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onExecute(value) },
                enabled = value.isNotBlank(),
            ) { Text("Ausführen") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Abbrechen") }
        },
    )
}

@Composable
private fun Result(result: String?) {
    if (result.isNullOrEmpty()) return
    val colors = MaterialTheme.colorScheme
    Text(
        result,
        style = MaterialTheme.typography.labelMedium,
        color = if (result.startsWith("✗")) colors.error else colors.primary,
    )
}
