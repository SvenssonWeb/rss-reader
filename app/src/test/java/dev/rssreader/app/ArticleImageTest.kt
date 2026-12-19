package dev.rssreader.app

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArticleImageTest {
    private val base = "https://example.org/posts/story"

    @Test
    fun usesMediaThumbnailBeforeEmbeddedImage() {
        val item = parseItem(
            """<item xmlns:m="http://search.yahoo.com/mrss/">
                <m:group><m:thumbnail url="/images/thumbnail.jpg"/></m:group>
            </item>""",
        )
        assertEquals(
            "https://example.org/images/thumbnail.jpg",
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
        assertEquals("https://example.org/image.png", findArticleImage(item, "", null, base))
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
        assertEquals("https://example.org/cover.png", findArticleImage(item, "", null, base))
    }

    @Test
    fun fallsBackToEmbeddedImagesAndSkipsUnsupportedUrls() {
        val item = parseItem("<item/>")
        val html = """<img src="data:image/png;base64,test"><img src="photo.png">"""
        assertEquals("https://example.org/posts/photo.png", findArticleImage(item, html, null, base))
        assertNull(findArticleImage(item, "<p>Text only</p>", null, base))
    }

    private fun parseItem(markup: String): Element =
        Jsoup.parse(markup, base, Parser.xmlParser()).children().first()!!
}
