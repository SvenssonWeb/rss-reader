package dev.rssreader.app

import org.jsoup.Jsoup
import java.net.URI

internal data class FeedCandidate(val url: String, val format: String, val title: String)

internal sealed interface FeedLookup {
    data class Website(val candidates: List<FeedCandidate>) : FeedLookup
    data class Direct(val feed: FeedSource, val articles: List<Article>) : FeedLookup
}

internal fun subscriptionUrl(input: String): String? {
    val value = input.trim()
    return normalizeFeedUrl(if ("://" in value) value else "https://$value")
}

internal fun advertisedFeeds(bytes: ByteArray, pageUrl: String): List<FeedCandidate> {
    val page = bytes.inputStream().use { Jsoup.parse(it, null, pageUrl) }
    val current = normalizeFeedUrl(pageUrl)
    val found = linkedMapOf<String, FeedCandidate>()
    for (link in page.select("link[rel][type][href]")) {
        val rel = link.attr("rel").lowercase().split(Regex("\\s+"))
        if ("alternate" !in rel || "stylesheet" in rel) continue
        val format = when (link.attr("type").substringBefore(';').trim().lowercase()) {
            "application/rss+xml" -> "RSS"
            "application/atom+xml" -> "Atom"
            else -> continue
        }
        val href = link.attr("href").trim()
        if (href.isBlank() || href.startsWith('#')) continue
        val reference = runCatching { URI(href) }.getOrNull() ?: continue
        if (reference.rawUserInfo != null || (reference.isAbsolute && normalizeFeedUrl(href) == null)) continue
        // Jsoup resolves relative links against the final response URL and any HTML base.
        val url = normalizeFeedUrl(link.absUrl("href")) ?: continue
        if (url == current) continue
        found.putIfAbsent(url, FeedCandidate(url, format, link.attr("title").trim().take(200)))
    }
    return found.values.toList()
}
