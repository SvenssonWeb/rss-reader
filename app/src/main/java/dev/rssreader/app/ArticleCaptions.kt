package dev.rssreader.app

import org.jsoup.Jsoup
import org.jsoup.nodes.Element

internal const val CAPTION_PREFIX = "rss-caption://view/"

internal data class ArticleMarkup(val html: String, val images: List<ArticleImage>) {
    fun captionFor(link: String): ArticleImage? {
        if (!link.startsWith(CAPTION_PREFIX)) return null
        val index = link.removePrefix(CAPTION_PREFIX).toIntOrNull() ?: return null
        return images.getOrNull(index)?.takeIf { it.caption.isNotBlank() }
    }
}

// A caption link must never be nested inside a publisher link. Move the original
// link down around its contents, preserving linked text and formatting as well.
private fun separateImageLinks(container: Element, link: Element) {
    for (node in container.childNodes().toList()) {
        if (node is Element && node.tagName() != "img" && node.selectFirst("img[src]") != null) {
            separateImageLinks(node, link)
        } else {
            val part = link.shallowClone()
            node.replaceWith(part)
            part.appendChild(node)
        }
    }
}

internal fun articleMarkup(content: String): ArticleMarkup {
    val document = Jsoup.parseBodyFragment(content)
    document.outputSettings().prettyPrint(false)
    val body = document.body()
    val images = body.select("img[src]").mapIndexed { index, image ->
        val caption = listOfNotNull(
            image.attr("title").trim().ifBlank { null },
            image.attr("alt").trim().ifBlank { null },
            image.closest("figure")?.selectFirst("figcaption")?.text()?.takeIf(String::isNotBlank),
        ).distinct().joinToString("\n\n")
        if (caption.isNotBlank()) {
            val link = image.closest("a")
            if (link != null && (link.childNodeSize() != 1 || image.parent() != link)) {
                separateImageLinks(link, link)
                link.unwrap()
            }
            val target = image.closest("a") ?: image
            val frame = Element("span").addClass("caption-frame")
            target.replaceWith(frame)
            frame.appendChild(target)
            frame.appendElement("a").addClass("caption-button")
                .attr("href", "$CAPTION_PREFIX$index")
                .attr("role", "button")
                .attr("aria-label", "View caption")
                .html("""<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="white" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 4h16v13H10l-5 4v-4H4zM8 9h8M8 13h5"/></svg>""")
        }
        ArticleImage(image.attr("src"), caption)
    }
    return ArticleMarkup(body.html(), images)
}
