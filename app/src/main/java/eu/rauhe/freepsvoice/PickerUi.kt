package eu.rauhe.freepsvoice

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/**
 * Multi-select chip list over a name universe with hit counts: search, selected chips first in
 * their own order, everything committed at once with the check mark. Sensors and actions share it.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PickerScreen(
    title: String,
    universe: Map<String, Int>?,
    error: String,
    selected: List<String>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var sel by remember { mutableStateOf(selected) }
    var query by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { BackButton(onDismiss) },
                actions = {
                    IconButton(onClick = { onSave(sel); onDismiss() }) {
                        Icon(Icons.Default.Check, contentDescription = "Speichern",
                            modifier = Modifier.size(32.dp))
                    }
                },
            )
        },
    ) { pad ->
        Column(
            modifier = Modifier.fillMaxSize().padding(pad).padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (error.isNotEmpty()) {
                Text(error, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                label = { Text("Suchen") }, singleLine = true,
                trailingIcon = {
                    Text("✕", modifier = Modifier
                        .clip(CircleShape)
                        .clickable { query = "" }
                        .padding(8.dp))
                },
            )
            if (universe == null && error.isEmpty()) {
                Text("Lade…", style = MaterialTheme.typography.bodyMedium)
            } else if (universe != null) {
                // Selected first in their own order, then the rest by device count.
                val rest = Picker.filter(Picker.editorOrder(universe), query).filter { it !in sel }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    sel.forEach { name ->
                        FilterChip(
                            selected = true,
                            onClick = { sel = sel - name },
                            label = { Text(name) },
                            trailingIcon = { Text("✕", modifier = Modifier.padding(start = 4.dp)) },
                        )
                    }
                    rest.forEach { name ->
                        FilterChip(
                            selected = false,
                            onClick = { sel = sel + name },
                            label = { Text("$name (${universe[name]})") },
                        )
                    }
                }
            }
        }
    }
}
