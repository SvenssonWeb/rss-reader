package dev.rssreader.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal fun RefreshOptions.description(): String {
    val launch = if (onOpen) "Refresh on open" else "No refresh on open"
    if (interval == RefreshInterval.OFF) return if (onOpen) "On open and manually" else "Manual only"
    val network = if (unmetered) "Unmetered only" else "Any network"
    return "$launch · Every ${interval.label} · $network"
}

@Composable
internal fun SettingsScreen(
    appearance: Appearance,
    sorting: Sorting,
    swipes: RowSwipes,
    refresh: RefreshOptions,
    onAppearance: () -> Unit,
    onSort: () -> Unit,
    onSwipes: () -> Unit,
    onRefresh: () -> Unit,
    onPrivacy: () -> Unit,
    onBack: () -> Unit,
    library: @Composable () -> Unit,
) {
    // Keep the drawer, current article and list scroll position mounted underneath.
    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize().semantics { paneTitle = "Settings" }) {
            Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(
                    Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onBack) { Text("Back") }
                    Text("Settings", Modifier.padding(start = 12.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge)
                }
                HorizontalDivider()
                Column(
                    Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SettingsGroup("Reading") {
                        SettingsItem("Appearance",
                            "${appearance.size.label} text · ${appearance.font.label} · ${appearance.density.label} lists",
                            action = onAppearance)
                        HorizontalDivider()
                        SettingsItem("Sort",
                            "Feeds · ${sorting.feeds.label}\nArticles · ${sorting.articles.label}", action = onSort)
                        HorizontalDivider()
                        SettingsItem("Swipe actions",
                            "Left · ${swipes.left.label}\nRight · ${swipes.right.label}", action = onSwipes)
                    }
                    SettingsGroup("Library") {
                        SettingsItem("Refresh settings", refresh.description(), action = onRefresh)
                        HorizontalDivider()
                        library()
                    }
                    SettingsGroup("Privacy") {
                        SettingsItem("Privacy policy", "Open in browser", action = onPrivacy)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column {
        Text(title, Modifier.padding(start = 8.dp, bottom = 6.dp).semantics { heading() },
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column { content() }
        }
    }
}

@Composable
internal fun SettingsItem(title: String, summary: String, enabled: Boolean = true, action: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = action)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("›", Modifier.padding(start = 12.dp).clearAndSetSemantics {},
            style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
    }
}
