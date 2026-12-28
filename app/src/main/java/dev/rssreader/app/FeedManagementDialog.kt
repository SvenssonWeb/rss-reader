package dev.rssreader.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private enum class FeedAction { Menu, Rename, Move, Unsubscribe }

@Composable
internal fun FeedManagementDialog(
    subscription: FeedSource,
    folders: List<String>,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
    onMove: (String) -> Unit,
    onUnsubscribe: () -> Unit,
) {
    var name by rememberSaveable(subscription.id) { mutableStateOf(subscription.name) }
    val destinations = folders.filterNot { it == subscription.category }
    var action by rememberSaveable(subscription.id) { mutableStateOf(FeedAction.Menu) }
    var folder by rememberSaveable(subscription.id) { mutableStateOf(destinations.firstOrNull()) }
    var newFolder by rememberSaveable(subscription.id) { mutableStateOf("") }
    val destination = folder ?: newFolder.trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(when (action) {
                FeedAction.Menu -> subscription.name
                FeedAction.Rename -> "Rename feed"
                FeedAction.Move -> "Move to folder"
                FeedAction.Unsubscribe -> "Unsubscribe?"
            })
        },
        text = {
            when (action) {
                FeedAction.Menu -> Column {
                    Text(
                        "Rename feed",
                        Modifier.fillMaxWidth().clickable { action = FeedAction.Rename }.padding(vertical = 14.dp),
                    )
                    Text(
                        "Move to folder",
                        Modifier.fillMaxWidth().clickable { action = FeedAction.Move }.padding(vertical = 14.dp),
                    )
                    Text(
                        "Unsubscribe",
                        Modifier.fillMaxWidth().clickable { action = FeedAction.Unsubscribe }.padding(vertical = 14.dp),
                    )
                }
                FeedAction.Rename -> OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Feed name") },
                    singleLine = true,
                )
                FeedAction.Move -> Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    destinations.forEach { name ->
                        FolderOption(name, folder == name, true) { folder = name }
                    }
                    FolderOption("New folder", folder == null, true) { folder = null }
                    if (folder == null) {
                        OutlinedTextField(
                            value = newFolder,
                            onValueChange = { newFolder = it },
                            label = { Text("Folder name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                FeedAction.Unsubscribe -> Text("Remove ${subscription.name} from your feeds? Starred and saved articles will stay available.")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            when (action) {
                FeedAction.Menu -> Unit
                FeedAction.Rename -> TextButton(
                    enabled = name.isNotBlank() && name.trim() != subscription.name,
                    onClick = { onRename(name.trim()) },
                ) { Text("Rename") }
                FeedAction.Move -> TextButton(
                    enabled = destination.isNotBlank() && !destination.equals(subscription.category, ignoreCase = true),
                    onClick = { onMove(destination) },
                ) { Text("Move") }
                FeedAction.Unsubscribe -> TextButton(onClick = onUnsubscribe) { Text("Unsubscribe") }
            }
        },
    )
}

@Composable
internal fun FolderDialog(
    original: String?,
    folders: List<String>,
    hasFeeds: Boolean,
    saving: Boolean,
    onSave: (String) -> Unit,
    onDelete: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(original) { mutableStateOf(original.orEmpty()) }
    var deleting by rememberSaveable(original) { mutableStateOf(false) }
    var destination by rememberSaveable(original) { mutableStateOf<String?>(null) }
    val others = folders.filterNot { it == original }
    val clean = name.trim()
    val duplicate = others.any { it.equals(clean, ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(when {
            deleting -> "Delete folder?"
            original == null -> "New folder"
            else -> "Manage folder"
        }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (deleting) {
                    if (hasFeeds) {
                        Text("Move all feeds from “$original” to another folder before deleting it. Your articles and read status will be kept.")
                        if (others.isEmpty()) Text("Create another folder first.")
                        Column(Modifier.selectableGroup()) {
                            others.forEach { folder ->
                                FolderOption(folder, destination == folder, !saving) { destination = folder }
                            }
                        }
                    } else Text("Delete the empty folder “$original”?")
                } else {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Folder name") },
                        enabled = !saving,
                        singleLine = true,
                        isError = duplicate,
                    )
                    if (duplicate) Text("This folder already exists.", color = MaterialTheme.colorScheme.error)
                    if (original != null) {
                        TextButton(enabled = !saving, onClick = { deleting = true }) {
                            Text("Delete folder", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            if (deleting) {
                TextButton(
                    enabled = !saving && (!hasFeeds || destination in others),
                    onClick = { onDelete(if (hasFeeds) destination else null) },
                ) { Text(if (hasFeeds) "Move and delete" else "Delete") }
            } else {
                TextButton(
                    enabled = !saving && clean.isNotEmpty() && clean != original && !duplicate,
                    onClick = { onSave(clean) },
                ) { Text(if (original == null) "Create" else "Rename") }
            }
        },
    )
}
