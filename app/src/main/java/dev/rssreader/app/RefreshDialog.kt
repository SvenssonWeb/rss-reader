package dev.rssreader.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun RefreshDialog(options: RefreshOptions, save: (RefreshOptions) -> Boolean, close: () -> Unit) {
    var onOpen by rememberSaveable { mutableStateOf(options.onOpen) }
    var interval by rememberSaveable { mutableStateOf(options.interval) }
    var unmetered by rememberSaveable { mutableStateOf(options.unmetered) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Refresh settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RefreshCheck("Refresh on open", onOpen) { onOpen = it }
                Choices("Background refresh", RefreshInterval.entries, interval, { it.label }) { interval = it }
                if (interval != RefreshInterval.OFF) {
                    RefreshCheck("Only on unmetered networks", unmetered) { unmetered = it }
                    Text("Android may delay background refresh to save battery or wait for a connection.")
                }
                Text("The network restriction applies only in the background. You can always tap Refresh.")
                if (failed) Text("Couldn’t schedule refresh. Try again.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (save(RefreshOptions(onOpen, interval, unmetered))) close() else failed = true
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
private fun RefreshCheck(label: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, onCheckedChange = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}
