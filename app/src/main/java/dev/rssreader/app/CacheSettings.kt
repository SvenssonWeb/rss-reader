package dev.rssreader.app

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The scheduled service and all reader windows share one process.
internal object OpenArticles {
    private val windows = ConcurrentHashMap<Any, String>()
    fun show(window: Any, id: String) { windows[window] = id }
    fun close(window: Any) { windows.remove(window) }
    fun contains(id: String) = windows.containsValue(id)
    fun intersects(ids: Set<String>) = windows.values.any { it in ids }
}

internal enum class Retention(val label: String, val days: Long) {
    FOREVER("Keep indefinitely", 0), WEEK("7 days", 7), MONTH("30 days", 30),
    QUARTER("90 days", 90), YEAR("365 days", 365);

    fun save(prefs: SharedPreferences) {
        prefs.edit().putString("cache_retention", name).apply()
    }

    companion object {
        fun load(prefs: SharedPreferences) =
            entries.find { it.name == prefs.all["cache_retention"] } ?: FOREVER
    }
}

internal fun ReaderDao.applyRetention(prefs: SharedPreferences, now: Long = System.currentTimeMillis()): Int {
    val policy = Retention.load(prefs)
    if (policy == Retention.FOREVER) return 0
    return clearCache(now - TimeUnit.DAYS.toMillis(policy.days), emptySet())
}

@Composable
internal fun CacheSettings(dao: ReaderDao, preferences: SharedPreferences) {
    var policy by remember { mutableStateOf(Retention.load(preferences)) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Set<String>?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun runCleanup(ids: Set<String>?) {
        busy = true
        status = null
        scope.launch {
            try {
                if (ids == null) {
                    val candidates = withContext(Dispatchers.IO) { dao.cachePreview() }
                    if (candidates.isEmpty()) status = "No eligible cached articles."
                    else preview = candidates
                } else {
                    val count = withContext(Dispatchers.IO) { dao.clearCache(null, ids) }
                    status = "Cached copies cleared: $count"
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                status = "Couldn’t clean up the cache. Try again."
            } finally {
                busy = false
            }
        }
    }

    SettingsItem("Article cache", policy.label) { editing = true }
    if (!editing) return
    status?.let { message ->
        AlertDialog(
            onDismissRequest = { status = null },
            title = { Text("Article cache") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { status = null }) { Text("OK") } },
        )
        return
    }
    val candidates = preview
    if (candidates != null) {
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Clear cached articles?") },
            text = { Text("Remove cached bodies and searchable text for read articles of any age? Eligible articles: ${candidates.size}. Titles, summaries and reading history stay. Feeds may no longer offer older articles.") },
            confirmButton = {
                TextButton(onClick = { preview = null; runCleanup(candidates) }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = { if (!busy) editing = false },
        title = { Text("Article cache") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Cleanup removes cached bodies and searchable text from read articles with original links. Saved, starred, unread and open articles are protected.")
                Text("Age is measured from publication. Automatic cleanup runs on open and after refresh. Undated articles stay.")
                Choices("Keep read articles for", Retention.entries, policy, { it.label }) {
                    it.save(preferences)
                    policy = it
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { runCleanup(null) }) { Text("Clear cache now") } },
        confirmButton = { TextButton(enabled = !busy, onClick = { editing = false; status = null }) { Text("Done") } },
    )
}
