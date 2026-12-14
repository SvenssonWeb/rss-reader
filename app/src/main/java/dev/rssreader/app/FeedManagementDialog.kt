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

private enum class FeedAction { Menu, Move, Unsubscribe }

@Composable
internal fun FeedManagementDialog(
    subscription: FeedSource,
    folders: List<String>,
    onDismiss: () -> Unit,
    onMove: (String) -> Unit,
    onUnsubscribe: () -> Unit,
) {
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
                FeedAction.Move -> "Move to folder"
                FeedAction.Unsubscribe -> "Unsubscribe?"
            })
        },
        text = {
            when (action) {
                FeedAction.Menu -> Column {
                    Text(
                        "Move to folder",
                        Modifier.fillMaxWidth().clickable { action = FeedAction.Move }.padding(vertical = 14.dp),
                    )
                    Text(
                        "Unsubscribe",
                        Modifier.fillMaxWidth().clickable { action = FeedAction.Unsubscribe }.padding(vertical = 14.dp),
                    )
                }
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
                FeedAction.Unsubscribe -> Text("Remove ${subscription.name} from your feeds?")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            when (action) {
                FeedAction.Menu -> Unit
                FeedAction.Move -> TextButton(
                    enabled = destination.isNotBlank() && !destination.equals(subscription.category, ignoreCase = true),
                    onClick = { onMove(destination) },
                ) { Text("Move") }
                FeedAction.Unsubscribe -> TextButton(onClick = onUnsubscribe) { Text("Unsubscribe") }
            }
        },
    )
}
