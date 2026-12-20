package dev.rssreader.app

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArticleImageTest {
    private val base = "https://example.org/posts/story"
    private val feedBase = "https://example.org/feeds/feed.xml"

    @Test
    fun usesMediaThumbnailBeforeEmbeddedImage() {
        val item = parseItem(
            """<item xmlns:m="http://search.yahoo.com/mrss/">
                <m:group><m:thumbnail url="/images/thumbnail.jpg"/></m:group>
            </item>""",
        )
        assertEquals(
            ArticleListImage("https://example.org/images/thumbnail.jpg", "https://example.org/full.jpg"),
            findArticleImage(item, """<img src="https://example.org/full.jpg">""", null, base),
        )
    }

    @Test
    fun usesNamespaceDeclaredOnTheThumbnailItself() {
        val item = parseItem(
            """<item>
                <m:thumbnail xmlns:m="http://search.yahoo.com/mrss/" url="/image.png"/>
            </item>""",
        )
        assertEquals(
            ArticleListImage("https://example.org/image.png", "https://example.org/image.png"),
            findArticleImage(item, "", null, base),
        )
    }

    @Test
    fun ignoresThumbnailInUnrelatedNamespace() {
        val item = parseItem(
            """<item xmlns:media="http://search.yahoo.com/mrss/">
                <media:thumbnail xmlns:media="https://example.org/other" url="/wrong.png"/>
            </item>""",
        )
        assertNull(findArticleImage(item, "", null, base))
    }

    @Test
    fun acceptsAtomImageEnclosureAndRejectsVideo() {
        val item = parseItem(
            """<entry>
                <link rel="enclosure" type="video/mp4" href="/movie.mp4"/>
                <link rel="enclosure" type="image/png" href="/cover.png"/>
            </entry>""",
        )
        assertEquals(
            ArticleListImage("https://example.org/cover.png", "https://example.org/cover.png"),
            findArticleImage(item, "", null, base),
        )
    }

    @Test
    fun fallsBackToEmbeddedImagesAndSkipsUnsupportedUrls() {
        val item = parseItem("<item/>")
        val html = """<img src="data:image/png;base64,test"><img src="photo.png">"""
        assertEquals(
            ArticleListImage("https://example.org/posts/photo.png", "https://example.org/posts/photo.png"),
            findArticleImage(item, html, null, base),
        )
        assertNull(findArticleImage(item, "<p>Text only</p>", null, base))
    }

    @Test
    fun resolvesRelativeMetadataAgainstFeedAndUsesFullMediaForPreview() {
        val item = parseItem(
            """<item xmlns:m="http://search.yahoo.com/mrss/">
                <m:thumbnail url="images/thumb.jpg"/>
                <m:content medium="image" url="images/full.jpg"/>
            </item>""",
        )
        assertEquals(
            ArticleListImage(
                "https://example.org/feeds/images/thumb.jpg",
                "https://example.org/feeds/images/full.jpg",
            ),
            findArticleImage(item, "<img src='alternative.png'>", null, base),
        )
    }

    @Test
    fun resolvesAtomEnclosureWithInheritedXmlBase() {
        val item = parseItem(
            """<entry xml:base="/assets/">
                <link rel="enclosure" type="image/png" href="cover.png"/>
            </entry>""",
        )
        assertEquals(
            ArticleListImage("https://example.org/assets/cover.png", "https://example.org/assets/cover.png"),
            findArticleImage(item, "", null, base),
        )
    }

    private fun parseItem(markup: String): Element =
        Jsoup.parse(markup, feedBase, Parser.xmlParser()).children().first()!!
}
