package dev.rssreader.app

import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.jsoup.safety.Safelist
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class FeedSource(val id: String, val name: String, val category: String, val url: String)

internal val feeds = listOf(
    FeedSource("farid", "Farid Zakaria’s Blog", "Technology", "https://fzakaria.com/feed.xml"),
    FeedSource("sweclockers", "SweClockers", "Technology", "https://www.sweclockers.com/feeds/nyheter"),
    FeedSource("gog", "GOG.com News", "Gaming", "https://www.gog.com/en/frontpage/rss"),
    FeedSource("xkcd", "xkcd", "Comics", "https://xkcd.com/rss.xml"),
)

internal data class Article(
    val id: String,
    val feedId: String,
    val feed: String,
    val published: Instant?,
    val title: String,
    val snippet: String,
    val html: String,
    val url: String?,
    val author: String?,
) {
    val date: String get() = published?.let { dateFormat.format(it.atZone(ZoneId.systemDefault())) }.orEmpty()
}

private val dateFormat = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
private val rssDateFormats = listOf(
    DateTimeFormatter.RFC_1123_DATE_TIME,
    DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss Z", Locale.ENGLISH),
)

internal class FeedRepository(private val directory: File) {
    suspend fun cached(feed: FeedSource): List<Article> = withContext(Dispatchers.IO) {
        runCatching { parse(feed, cache(feed).readFully()) }.getOrDefault(emptyList())
    }

    suspend fun refresh(feed: FeedSource): List<Article> = withContext(Dispatchers.IO) {
        val connection = URI(feed.url).toURL().openConnection() as HttpURLConnection
        val bytes = try {
            connection.connectTimeout = 12_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", "RSSReader/0.1 (Android RSS client)")
            connection.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml, */*")
            if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}")
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > 5 * 1024 * 1024) throw IOException("Feed exceeds 5 MB")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
        val articles = parse(feed, bytes)
        val file = cache(feed)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: IOException) {
            file.failWrite(output)
            throw error
        }
        articles
    }

    private fun cache(feed: FeedSource) = AtomicFile(File(directory, "${feed.id}.xml"))

    private fun parse(feed: FeedSource, bytes: ByteArray): List<Article> {
        val document = bytes.inputStream().use { Jsoup.parse(it, null, feed.url, Parser.xmlParser()) }
        val root = document.children().firstOrNull()
        if (root?.tagName()?.substringAfter(':')?.lowercase() !in setOf("rss", "feed", "rdf")) {
            throw IOException("Response is not an RSS or Atom feed")
        }
        return document.select("item, entry").mapNotNull { item ->
            val title = Jsoup.parseBodyFragment(item.field("title").orEmpty()).text().ifBlank { "Untitled article" }
            val link = item.children().firstOrNull {
                it.tagName().substringAfter(':') == "link" && it.attr("rel") in listOf("", "alternate")
            }
            val url = link?.let { safeWebUrl(it.attr("href").ifBlank { it.wholeText() }, feed.url) }
            val guid = item.field("guid", "id") ?: url ?: item.field("title") ?: return@mapNotNull null
            val description = item.markup("description", "summary")
            val body = item.markup("content:encoded", "content") ?: description.orEmpty()
            val html = cleanArticleHtml(body, url ?: feed.url)
            val snippet = Jsoup.parseBodyFragment(description ?: html).text().take(350)
            val published = item.field("pubDate", "published", "date", "updated")?.let(::parseDate)
            val author = item.child("author")?.field("name") ?: item.field("creator", "author")
            Article("${feed.id}:$guid", feed.id, feed.name, published, title, snippet, html, url, author)
        }.distinctBy { it.id }
    }
}

private val articleTags = Safelist.relaxed()
    .addTags("figure", "figcaption")
    .addAttributes("img", "title", "alt", "src")
    .removeProtocols("a", "href", "ftp", "mailto")

internal fun cleanArticleHtml(html: String, base: String): String = Jsoup.clean(html, base, articleTags)

private fun Element.child(name: String): Element? = children().firstOrNull {
    it.tagName() == name || it.tagName().substringAfter(':') == name
}

private fun Element.field(vararg names: String): String? =
    names.firstNotNullOfOrNull { child(it)?.wholeText()?.trim()?.takeIf(String::isNotEmpty) }

private fun Element.markup(vararg names: String): String? = names.firstNotNullOfOrNull { name ->
    child(name)?.let { element ->
        (if (element.childrenSize() > 0) element.html() else element.wholeText()).takeIf(String::isNotBlank)
    }
}

private fun parseDate(date: String): Instant? =
    runCatching { Instant.parse(date) }.getOrNull()
        ?: runCatching { java.time.OffsetDateTime.parse(date).toInstant() }.getOrNull()
        ?: rssDateFormats.firstNotNullOfOrNull { format ->
            runCatching { ZonedDateTime.parse(date, format).toInstant() }.getOrNull()
        }

private fun safeWebUrl(value: String, base: String): String? =
    runCatching { URI(base).resolve(value.trim()) }.getOrNull()
        ?.takeIf { it.scheme in setOf("http", "https") && it.host != null }
        ?.toASCIIString()
