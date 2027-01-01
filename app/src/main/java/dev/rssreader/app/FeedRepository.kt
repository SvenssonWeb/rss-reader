package dev.rssreader.app

import android.net.Network
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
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
import java.util.UUID
import org.json.JSONArray
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

internal data class FeedSource(val id: String, val name: String, val category: String, val url: String)

internal val starterFeeds = listOf(
    FeedSource("farid", "Farid Zakaria’s Blog", "Technology", "https://fzakaria.com/feed.xml"),
    FeedSource("sweclockers", "SweClockers", "Technology", "https://www.sweclockers.com/feeds/nyheter"),
    FeedSource("gog", "GOG.com News", "Gaming", "https://www.gog.com/en/frontpage/rss"),
    FeedSource("xkcd", "xkcd", "Comics", "https://xkcd.com/rss.xml"),
)

internal fun legacyFeeds(value: String): List<FeedSource> {
    val saved = JSONArray(value)
    return List(saved.length()) { index ->
        val item = saved.getJSONObject(index)
        FeedSource(item.getString("id"), item.getString("name"), item.getString("category"), item.getString("url"))
    }
}

internal fun normalizeFeedUrl(input: String): String? {
    val trimmed = input.trim().substringBefore('#')
    val uri = runCatching { URI(trimmed).normalize() }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme !in setOf("http", "https") || uri.host == null || uri.userInfo != null) return null
    val authority = uri.host.lowercase(Locale.ROOT) + if (uri.port > 0 && uri.port != 443) ":${uri.port}" else ""
    val query = uri.rawQuery?.let { "?$it" }.orEmpty()
    return "https://$authority${uri.rawPath.ifEmpty { "/" }}$query"
}

@Entity(tableName = "articles", indices = [Index("feedId")])
internal data class Article(
    @PrimaryKey val id: String,
    val feedId: String,
    val feed: String,
    val published: Instant?,
    val title: String,
    val snippet: String,
    val html: String,
    val url: String?,
    val author: String?,
    val discussionUrl: String?,
    @Embedded val listImage: ArticleListImage?,
) {
    val date: String get() = published?.let { dateFormat.format(it.atZone(ZoneId.systemDefault())) }.orEmpty()
}

private val dateFormat = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
private val rssDateFormats = listOf(
    DateTimeFormatter.RFC_1123_DATE_TIME,
    DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss Z", Locale.ENGLISH),
)

internal class FeedRepository(private val directory: File) {
    fun legacyCache(feed: FeedSource): List<Article> {
        val file = AtomicFile(File(directory, "${feed.id}.xml"))
        val bytes = try {
            file.readFully()
        } catch (_: java.io.FileNotFoundException) {
            return emptyList()
        }
        return parse(feed, parseFeedXml(bytes, feed.url))
    }

    suspend fun refresh(feed: FeedSource, network: Network? = null): List<Article> = withContext(Dispatchers.IO) {
        val bytes = download(feed.url, network).bytes
        parse(feed, parseFeedXml(bytes, feed.url))
    }

    suspend fun lookup(url: String, folder: String): FeedLookup = withContext(Dispatchers.IO) {
        val response = download(url)
        identify(response.bytes, url, response.finalUrl, folder)
    }

    internal fun identify(bytes: ByteArray, url: String, finalUrl: String, folder: String): FeedLookup {
        val root = feedRoot(bytes, finalUrl)
            ?: return FeedLookup.Website(advertisedFeeds(bytes, finalUrl))
        val channel = root.child("channel") ?: root
        val name = Jsoup.parseBodyFragment(channel.field("title").orEmpty()).text()
            .ifBlank { URI(url).host }
        val feed = FeedSource(UUID.randomUUID().toString(), name, folder, url)
        val articles = parse(feed, root)
        return FeedLookup.Direct(feed, articles)
    }

    private data class Download(val bytes: ByteArray, val finalUrl: String)

    private suspend fun download(url: String, network: Network? = null): Download {
        val target = URI(url).toURL()
        val connection = (network?.openConnection(target) ?: target.openConnection()) as HttpURLConnection
        return withTimeoutOrNull(45_000L) {
            suspendCancellableCoroutine<Download> { pending ->
                // Disconnect off the main thread even when JobScheduler stops the job on it.
                pending.invokeOnCancellation {
                    Dispatchers.IO.dispatch(pending.context) { runCatching { connection.disconnect() } }
                }
                Dispatchers.IO.dispatch(pending.context) {
                    if (pending.isActive) {
                        pending.resumeWith(runCatching { readResponse(connection) { pending.isActive } })
                    }
                }
            }
        } ?: throw IOException("Download timed out")
    }

    private fun readResponse(connection: HttpURLConnection, active: () -> Boolean): Download {
        return try {
            connection.connectTimeout = 12_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", "RSSReader/0.1 (Android RSS client)")
            connection.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml, */*")
            if (!active()) throw IOException("Download stopped")
            if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}")
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    if (!active()) throw IOException("Download stopped")
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > 5 * 1024 * 1024) throw IOException("Feed exceeds 5 MB")
                    output.write(buffer, 0, count)
                }
                Download(output.toByteArray(), connection.url.toExternalForm())
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun parseFeedXml(bytes: ByteArray, url: String): Element =
        feedRoot(bytes, url) ?: throw IOException("Response is not an RSS or Atom feed")

    private fun feedRoot(bytes: ByteArray, url: String): Element? {
        val document = bytes.inputStream().use { Jsoup.parse(it, null, url, Parser.xmlParser()) }
        val root = document.children().firstOrNull()
        if (root == null || root.tagName().substringAfter(':').lowercase() !in setOf("rss", "feed", "rdf")) {
            return null
        }
        return root
    }

    private fun parse(feed: FeedSource, root: Element): List<Article> {
        val items = when (root.tagName().substringAfter(':').lowercase()) {
            "rss" -> root.child("channel")?.children().orEmpty()
            else -> root.children()
        }
        return items.filter { it.tagName().substringAfter(':') in setOf("item", "entry") }.mapNotNull { item ->
            val title = Jsoup.parseBodyFragment(item.field("title").orEmpty()).text().ifBlank { "Untitled article" }
            val link = item.children().firstOrNull {
                it.tagName().substringAfter(':') == "link" && it.attr("rel") in listOf("", "alternate")
            }
            val url = link?.let { safeWebUrl(it.attr("href").ifBlank { it.wholeText() }, feed.url) }
            val replies = item.children().firstOrNull {
                it.tagName().substringAfter(':') == "link" && it.attr("rel") == "replies" &&
                    it.attr("type").substringBefore(';').trim() in setOf("", "text/html", "application/xhtml+xml")
            }
            val discussionUrl = (item.field("comments") ?: replies?.attr("href"))
                ?.takeIf(String::isNotBlank)?.let { safeWebUrl(it, feed.url) }?.takeUnless { it == url }
            val guid = item.field("guid", "id") ?: url ?: item.field("title") ?: return@mapNotNull null
            val description = item.markup("description", "summary")
            val body = item.markup("content:encoded", "content") ?: description.orEmpty()
            val html = cleanArticleHtml(body, url ?: feed.url)
            val listImage = findArticleImage(item, html, description, url ?: feed.url)
            val snippet = Jsoup.parseBodyFragment(description ?: html).text().take(350)
            val published = item.field("pubDate", "published", "date", "updated")?.let(::parseDate)
            val author = item.child("author")?.field("name") ?: item.field("creator", "author")
            Article("${feed.id}:$guid", feed.id, feed.name, published, title, snippet, html, url, author, discussionUrl, listImage)
        }.distinctBy { it.id }
    }
}

internal data class ArticleListImage(val thumbnailUrl: String, val previewUrl: String)

internal fun findArticleImage(item: Element, html: String, description: String?, articleBase: String): ArticleListImage? {
    val media = item.getAllElements().toList().filter { element ->
        val prefix = element.tagName().substringBefore(':', "")
        if (prefix.isEmpty()) return@filter false
        val declaration = "xmlns:$prefix"
        val namespace = (listOf(element) + element.parents())
            .firstOrNull { it.hasAttr(declaration) }?.attr(declaration)
        namespace == "http://search.yahoo.com/mrss/" || (namespace == null && prefix == "media")
    }
    val thumbnail = media.filter { it.tagName().substringAfter(':') == "thumbnail" }
        .firstNotNullOfOrNull { secureImageUrl(it.attr("url"), metadataBase(it)) }
    val fullMedia = media.filter {
        it.tagName().substringAfter(':') == "content" &&
            (it.attr("medium") == "image" || it.attr("type").startsWith("image/"))
    }.firstNotNullOfOrNull { secureImageUrl(it.attr("url"), metadataBase(it)) }
    val enclosure = item.children().toList().filter {
            val tag = it.tagName().substringAfter(':')
            it.attr("type").startsWith("image/") &&
                (tag == "enclosure" || (tag == "link" && it.attr("rel") == "enclosure"))
    }.firstNotNullOfOrNull { secureImageUrl(it.attr("url").ifBlank { it.attr("href") }, metadataBase(it)) }
    val embedded = (Jsoup.parseBodyFragment(html).select("img[src]") +
        Jsoup.parseBodyFragment(description.orEmpty()).select("img[src]"))
        .firstNotNullOfOrNull { secureImageUrl(it.attr("src"), articleBase) }
    val preview = fullMedia ?: enclosure ?: embedded ?: thumbnail ?: return null
    return ArticleListImage(thumbnail ?: preview, preview)
}

private fun metadataBase(element: Element): String =
    (element.parents().toList().asReversed() + element).fold(element.baseUri()) { base, ancestor ->
        ancestor.attr("xml:base").takeIf(String::isNotBlank)?.let { safeWebUrl(it, base) } ?: base
    }

private fun secureImageUrl(value: String, base: String): String? =
    value.takeIf(String::isNotBlank)?.let { safeWebUrl(it, base) }?.takeIf { it.startsWith("https://") }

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
