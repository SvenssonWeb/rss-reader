package dev.rssreader.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

internal enum class ArticleFilter { All, Unread, Read, Starred, Saved }

internal fun ArticleFilter.matches(id: String, read: Set<String>, marks: Set<ArticleMark>) = when (this) {
    ArticleFilter.All -> true
    ArticleFilter.Unread -> id !in read
    ArticleFilter.Read -> id in read
    ArticleFilter.Starred -> ArticleMark(id, CollectionKind.Starred) in marks
    ArticleFilter.Saved -> ArticleMark(id, CollectionKind.Saved) in marks
}

internal fun Article.matchesSearch(term: String, bodies: Set<String>) =
    term.isEmpty() || id in bodies || title.contains(term, ignoreCase = true) ||
        snippet.contains(term, ignoreCase = true)

internal data class Matches(val ids: Set<String> = emptySet(), val failed: Boolean = false)

@Composable
internal fun searchBodies(dao: ReaderDao, term: String, retry: Int): Matches? = key(dao, term, retry) {
    if (term.isEmpty()) Matches() else produceState<Matches?>(null) {
        try {
            delay(250)
            withContext(Dispatchers.IO) {
                for (id in dao.unindexedIds()) {
                    ensureActive()
                    dao.indexExisting(id)
                }
                dao.bodyMatches(term).collect { value = Matches(it.toHashSet()) }
            }
        } catch (_: android.database.SQLException) {
            value = Matches(failed = true)
        }
    }.value
}

@Composable
internal fun SearchControls(
    query: String, changeQuery: (String) -> Unit,
    everywhere: Boolean, changeScope: (Boolean) -> Unit,
    filter: ArticleFilter, changeFilter: (ArticleFilter) -> Unit,
    close: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        OutlinedTextField(
            value = query, onValueChange = changeQuery, singleLine = true,
            label = { Text("Search cached articles") }, modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                if (query.isNotEmpty()) TextButton(onClick = { changeQuery("") }) { Text("Clear") }
            },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = everywhere, onClick = { changeScope(!everywhere) },
                label = { Text(if (everywhere) "All sources" else "Current source") })
            Box {
                TextButton(onClick = { menu = true }) { Text("${filter.name} ▾") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    ArticleFilter.entries.forEach { option ->
                        DropdownMenuItem(text = { Text(option.name) }, onClick = {
                            changeFilter(option)
                            menu = false
                        })
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = close) { Text("Close") }
        }
    }
}
