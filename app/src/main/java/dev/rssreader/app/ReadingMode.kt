package dev.rssreader.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.IOException

internal suspend fun loadReadingMode(url: String): String = withContext(Dispatchers.IO) {
    val httpsUrl = if (url.startsWith("http://")) "https://" + url.removePrefix("http://") else url
    val document = Jsoup.connect(httpsUrl)
        .userAgent("Mozilla/5.0 (Android) RSSReader/0.1")
        .timeout(15_000)
        .maxBodySize(5 * 1024 * 1024)
        .get()
    val host = document.location().let { java.net.URI(it).host }
    val comic = if (host in setOf("xkcd.com", "www.xkcd.com")) document.selectFirst("#comic") else null
    document.select(
        "script, style, nav, aside, footer, form, iframe, dialog, [aria-hidden=true], " +
            "[role=navigation], .advertisement, .related-articles, .article-comments, #comments",
    ).remove()
    val bodySelector = "[itemprop=articleBody], .article-body, .article__body, .article-content, " +
        ".post-content, .entry-content, .news-content"
    val explicitBody = document.select(bodySelector).toList().filter(::hasArticleText).maxByOrNull(::contentScore)
    val content = comic ?: explicitBody ?: document.select("article, main, [role=main]")
        .toList().filter(::hasArticleText)
        .maxByOrNull(::contentScore)
        ?: throw IOException("The article body was not found")
    val body = cleanArticleHtml(content.html(), document.location())
    if (body.isBlank()) throw IOException("The article has no readable content")
    body
}

private fun hasArticleText(element: Element): Boolean =
    element.text().length >= 100 && element.selectFirst("p") != null

private fun contentScore(element: Element): Int {
    val paragraphText = element.select("p").sumOf { it.text().length }
    val linkedText = element.select("a").sumOf { it.text().length }
    val semanticBonus = when {
        element.hasAttr("itemprop") -> 350
        element.tagName() == "article" -> 180
        else -> 0
    }
    return paragraphText - linkedText * 2 + semanticBonus
}
