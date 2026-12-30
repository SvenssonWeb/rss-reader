package dev.rssreader.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
    candidates: List<FeedCandidate>,
    subscribed: Set<String>,
    onEdit: () -> Unit,
    onAdd: (String, String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf(initialFolder ?: folders.firstOrNull()) }
    var newFolder by rememberSaveable { mutableStateOf("") }
    var choice by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = candidates.firstOrNull { it.url == choice && it.url !in subscribed }
    val destination = folder ?: newFolder.trim()

    val scroll = rememberScrollState()
    LaunchedEffect(candidates) { if (candidates.isNotEmpty()) scroll.scrollTo(0) }
    AlertDialog(
        onDismissRequest = { if (!adding) onDismiss() },
        title = { Text("Add feed") },
        text = {
            Column(
                Modifier.verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; choice = null; onEdit() },
                    label = { Text("Website or feed URL") },
                    singleLine = true,
                    enabled = !adding,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (adding) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                if (candidates.isNotEmpty()) {
                    val allSubscribed = candidates.all { it.url in subscribed }
                    Text(if (allSubscribed) "Already subscribed to all feeds on this page." else "Choose a feed",
                        style = MaterialTheme.typography.titleSmall)
                    LazyColumn(Modifier.heightIn(max = 220.dp).selectableGroup()) {
                        items(candidates, key = { it.url }) { candidate ->
                            val existing = candidate.url in subscribed
                            val label = buildString {
                                append(candidate.format)
                                if (candidate.title.isNotBlank()) append(" · ").append(candidate.title)
                                if (existing) append(" · Already subscribed")
                                append('\n').append(candidate.url)
                            }
                            FolderOption(label, selected == candidate, !existing && !adding) {
                                choice = candidate.url
                            }
                        }
                    }
                }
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
            }
        },
        confirmButton = {
            TextButton(
                enabled = !adding && url.isNotBlank() && destination.isNotBlank() &&
                    (candidates.isEmpty() || selected != null),
                onClick = { onAdd(selected?.url ?: url, destination, selected != null) },
            ) { Text(if (candidates.isEmpty()) "Find or subscribe" else "Subscribe") }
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
