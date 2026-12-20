package dev.rssreader.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.HttpStatusException
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI

internal class ReadingModeException(message: String) : IOException(message)

internal suspend fun loadReadingMode(url: String, title: String): String = withContext(Dispatchers.IO) {
    val httpsUrl = if (url.startsWith("http://")) "https://" + url.removePrefix("http://") else url
    val document = try {
        Jsoup.connect(httpsUrl)
            .userAgent("RSSReader/0.1 (Android)")
            .header("Accept", "text/html, application/xhtml+xml")
            .timeout(15_000)
            .maxBodySize(5 * 1024 * 1024)
            .get()
    } catch (error: HttpStatusException) {
        val message = when (error.statusCode) {
            401, 403 -> "The publisher declined the reader’s request (HTTP ${error.statusCode})."
            429 -> "The publisher is limiting requests. Try again later."
            else -> "The publisher returned HTTP ${error.statusCode}."
        }
        throw ReadingModeException(message)
    }
    extractReadingMode(document, title)
}

internal fun extractReadingMode(html: String, url: String, title: String): String =
    extractReadingMode(Jsoup.parse(html, url), title)

private const val ARTICLE_BODY_SELECTOR =
    "[itemprop~=articleBody], .article-body, .article__body, .article-content, .article-text, " +
        ".post-content, .entry-content, .news-content, .story-body, .story-content"

private const val NON_CONTENT_SELECTOR =
    "script, style, nav, aside, footer, form, iframe, dialog, [hidden], [aria-hidden=true], " +
        "[role=navigation], [role=complementary], [role=dialog], .advertisement, .related-articles, " +
        ".related-posts, .article-comments, #comments, .social-share, .share-buttons, .socials"

private fun extractReadingMode(document: Document, title: String): String {
    if (document.title().contains("Just a moment", ignoreCase = true) ||
        document.selectFirst("#challenge-form, #cf-challenge-running") != null
    ) {
        throw ReadingModeException("The publisher requires browser verification.")
    }

    val host = runCatching { URI(document.location()).host }.getOrNull()
    val comic = if (host in setOf("xkcd.com", "www.xkcd.com")) document.selectFirst("#comic") else null
    document.select(NON_CONTENT_SELECTOR).remove()
    document.select("[style]").toList().filter { element ->
        val style = element.attr("style").replace(" ", "").lowercase()
        style.contains("display:none") || style.contains("visibility:hidden")
    }.forEach { it.remove() }

    val candidate = comic
        ?: document.select(ARTICLE_BODY_SELECTOR).toList()
            .filter { hasArticleText(it, explicit = true) }.maxByOrNull(::contentScore)
        ?: document.select("article, main, [role=main]").toList()
            .filter { hasArticleText(it, explicit = it.tagName() == "article") }.maxByOrNull(::contentScore)
        ?: document.select("section, div").toList()
            .filter { it.select("p").size >= 2 && hasArticleText(it, explicit = false) }
            .maxByOrNull(::contentScore)
    val content = candidate
        ?.clone() ?: throw ReadingModeException("No readable article body was found on the page.")

    if (title.isNotBlank()) {
        content.select("h1").firstOrNull { it.text().equals(title.trim(), ignoreCase = true) }?.remove()
    }
    restoreLazyImages(content, content.baseUri())
    val body = cleanArticleHtml(content.html(), content.baseUri())
    val result = Jsoup.parseBodyFragment(body)
    if (result.text().isBlank() && result.selectFirst("img[src]") == null) {
        throw ReadingModeException("The article has no readable content.")
    }
    return body
}

private fun hasArticleText(element: Element, explicit: Boolean): Boolean {
    val text = element.text()
    if (text.isBlank()) return explicit && element.selectFirst("img") != null
    val paragraphText = element.select("p, pre, blockquote").sumOf { it.text().length }
    val linkedText = element.select("a").sumOf { it.text().length }
    val meaningfulText = text.length - linkedText
    return meaningfulText >= (if (explicit) 20 else 80) &&
        (paragraphText >= (if (explicit) 15 else 45) ||
            (explicit && element.selectFirst("img, table, ul, ol") != null)) &&
        linkedText * 4 < text.length * 3
}

private fun contentScore(element: Element): Int {
    val paragraphs = element.select("p, pre, blockquote")
    val paragraphText = paragraphs.sumOf { it.text().length }
    val linkedText = element.select("a").sumOf { it.text().length }
    val semanticBonus = when {
        element.hasAttr("itemprop") -> 350
        element.tagName() == "article" -> 180
        else -> 0
    }
    return paragraphText + paragraphs.size * 15 - linkedText * 2 + semanticBonus
}

private fun restoreLazyImages(content: Element, base: String) {
    for (image in content.select("img")) {
        val current = resolveImage(image.attr("src"), base)
        val placeholder = current == null || Regex("(?i)(placeholder|spacer|blank|transparent|pixel|loading)")
            .containsMatchIn(URI(current).path.orEmpty().substringAfterLast('/'))
        if (!placeholder) continue
        val source = listOf("data-src", "data-original", "data-lazy-src")
            .firstNotNullOfOrNull { attribute -> resolveImage(image.attr(attribute), base) }
            ?: listOf("data-srcset", "srcset").firstNotNullOfOrNull { attribute ->
                srcsetUrls(image.attr(attribute)).asReversed().firstNotNullOfOrNull { candidate ->
                    resolveImage(candidate, base)
                }
            } ?: current
        if (source != null) image.attr("src", source)
    }
}

private fun srcsetUrls(value: String): List<String> {
    val urls = mutableListOf<String>()
    var index = 0
    while (index < value.length) {
        while (index < value.length && (value[index].isWhitespace() || value[index] == ',')) index++
        val start = index
        while (index < value.length && !value[index].isWhitespace()) index++
        val token = value.substring(start, index)
        if (token.isEmpty()) break
        urls.add(token.trimEnd(','))
        if (!token.endsWith(',')) {
            while (index < value.length && value[index] != ',') index++
        }
    }
    return urls
}

private fun resolveImage(value: String, base: String): String? =
    value.trim().takeIf(String::isNotEmpty)?.let { source ->
        runCatching { URI(base).resolve(source) }.getOrNull()
            ?.takeIf { it.scheme in setOf("http", "https") && it.host != null }
            ?.toASCIIString()
    }
