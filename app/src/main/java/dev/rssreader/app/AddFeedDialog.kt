package dev.rssreader.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun AddFeedDialog(
    folders: List<String>,
    initialFolder: String?,
    adding: Boolean,
    error: String?,
    onAdd: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf(initialFolder ?: folders.firstOrNull()) }
    var newFolder by rememberSaveable { mutableStateOf("") }
    val destination = folder ?: newFolder.trim()

    AlertDialog(
        onDismissRequest = { if (!adding) onDismiss() },
        title = { Text("Add feed") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("RSS or Atom URL") },
                    singleLine = true,
                    enabled = !adding,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Folder", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    folders.forEach { name ->
                        FolderOption(name, folder == name, !adding) { folder = name }
                    }
                    FolderOption("New folder", folder == null, !adding) { folder = null }
                }
                if (folder == null) {
                    OutlinedTextField(
                        value = newFolder,
                        onValueChange = { newFolder = it },
                        label = { Text("Folder name") },
                        singleLine = true,
                        enabled = !adding,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (adding) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !adding && url.isNotBlank() && destination.isNotBlank(),
                onClick = { onAdd(url, destination) },
            ) { Text("Subscribe") }
        },
        dismissButton = { TextButton(enabled = !adding, onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun FolderOption(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, Modifier.padding(start = 12.dp))
    }
}
