package dev.rssreader.app

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun OpmlImport.summary() =
    "New feeds: ${feeds.size}\nNew folders: ${folders.size}\nDuplicates: $duplicates\nUnsupported entries: $skipped"

@Composable
internal fun OpmlActions(
    dao: ReaderDao,
    session: ReadingSession,
    update: suspend (ReaderDao.() -> Unit) -> Unit,
    refresh: () -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmExport by rememberSaveable { mutableStateOf(false) }

    fun runTask(failure: String, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                work()
            } catch (error: CancellationException) {
                throw error
            } catch (_: OpmlLimitException) {
                message = "This library exceeds the OPML limits (5 MB, 50,000 entries). No subscriptions were written."
            } catch (_: Exception) {
                message = failure
            } finally {
                busy = false
            }
        }
    }

    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) runTask("Couldn’t open this file. Choose a valid OPML file up to 5 MB.") {
            session.opmlPreview = withContext(Dispatchers.IO) {
                val doc = checkNotNull(resolver.openInputStream(uri)).use(::readOpml)
                doc to dao.previewOpml(doc)
            }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri ->
        if (uri != null) runTask("Couldn’t save OPML. Try another location.") {
            val count = withContext(Dispatchers.IO) {
                val (folders, feeds) = dao.exportOpml()
                val bytes = exportBytes(folders, feeds)
                checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                feeds.size
            }
            message = "Exported $count feeds."
        }
    }
    SettingsItem("Import OPML", "Preview feeds and folders before adding them", !busy) {
        open.launch(arrayOf("*/*"))
    }
    HorizontalDivider()
    SettingsItem("Export OPML", "Save feeds and folders to a file", !busy) { confirmExport = true }
    if (busy) AlertDialog(
        onDismissRequest = {},
        title = { Text("Processing OPML") },
        text = { LinearProgressIndicator() },
        confirmButton = {},
    )
    if (confirmExport) AlertDialog(
        onDismissRequest = { confirmExport = false },
        title = { Text("Export subscriptions?") },
        text = { Text("The file contains folder names and feed URLs, which may include private access links. Articles and reading history stay on this device.") },
        confirmButton = {
            TextButton(onClick = {
                confirmExport = false
                save.launch("rss-reader.opml")
            }) { Text("Choose location") }
        },
        dismissButton = { TextButton(onClick = { confirmExport = false }) { Text("Cancel") } },
    )
    session.opmlPreview?.let { (doc, plan) ->
        AlertDialog(
            onDismissRequest = { session.opmlPreview = null },
            title = { Text("Import subscriptions?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(plan.summary())
                    Text("\nExisting subscriptions and reading history stay unchanged. Only import files you trust. New feeds will refresh automatically.")
                    if (doc.feeds.any { it.path.isEmpty() }) Text("Feeds without a folder go into Unfiled.")
                }
            },
            confirmButton = {
                TextButton(enabled = plan.feeds.isNotEmpty() || plan.folders.isNotEmpty(), onClick = {
                    session.opmlPreview = null
                    runTask("Couldn’t import subscriptions.") {
                        lateinit var result: OpmlImport
                        update { result = importOpml(doc) }
                        if (result.feeds.isNotEmpty()) refresh()
                        message = "Import complete\n\n${result.summary()}"
                    }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { session.opmlPreview = null }) { Text("Cancel") } },
        )
    }
    message?.let {
        AlertDialog(
            onDismissRequest = { message = null },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
        )
    }
}
