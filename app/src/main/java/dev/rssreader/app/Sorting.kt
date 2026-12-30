package dev.rssreader.app

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

internal enum class FeedOrder(val label: String) {
    ORIGINAL("Subscription order"), NAME("Name A–Z"), REVERSE("Name Z–A");

    fun arrange(feeds: List<FeedSource>): List<FeedSource> = when (this) {
        ORIGINAL -> feeds
        NAME -> feeds.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        REVERSE -> feeds.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.name })
    }
}

internal enum class ArticleOrder(val label: String) {
    NEWEST("Newest first"), OLDEST("Oldest first"), TITLE("Title A–Z"), FEED("Feed name, then newest");

    // Room supplies newest first with undated rows last. Stable sorts retain that order for ties.
    fun arrange(articles: List<Article>): List<Article> = when (this) {
        NEWEST -> articles
        OLDEST -> articles.sortedWith(compareBy(nullsLast(naturalOrder<java.time.Instant>())) { it.published })
        TITLE -> articles.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        FEED -> articles.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.feed })
    }
}

internal data class Sorting(
    val feeds: FeedOrder = FeedOrder.ORIGINAL,
    val articles: ArticleOrder = ArticleOrder.NEWEST,
) {
    fun save(preferences: SharedPreferences) {
        preferences.edit().putString("feed_order", feeds.name)
            .putString("article_order", articles.name).apply()
    }

    companion object {
        fun load(values: Map<String, *>) = Sorting(
            FeedOrder.entries.find { it.name == values["feed_order"] } ?: FeedOrder.ORIGINAL,
            ArticleOrder.entries.find { it.name == values["article_order"] } ?: ArticleOrder.NEWEST,
        )
    }
}

@Composable
internal fun SortingDialog(value: Sorting, change: (Sorting) -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Sort feeds and articles") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Choices("Feeds within each folder", FeedOrder.entries, value.feeds, { it.label }) {
                    change(value.copy(feeds = it))
                }
                Choices("Articles in all lists", ArticleOrder.entries, value.articles, { it.label }) {
                    change(value.copy(articles = it))
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
        dismissButton = { TextButton(onClick = { change(Sorting()) }) { Text("Reset") } },
    )
}
