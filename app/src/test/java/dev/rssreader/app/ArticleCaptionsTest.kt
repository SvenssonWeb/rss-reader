package dev.rssreader.app

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class ArticleCaptionsTest {
    @Test
    fun blankCaptionsLeaveImagesAndLinksAlone() {
        val markup = articleMarkup("""<a href="https://example.org"><img src="a" alt=" " title=""></a><img src="b">""")
        val body = Jsoup.parseBodyFragment(markup.html)
        assertTrue(body.select(".caption-button").isEmpty())
        assertEquals("a", body.select("a > img").attr("src"))
        assertNull(markup.captionFor(CAPTION_PREFIX + "0"))
    }

    @Test
    fun captionUsesTitleAltAndFigureWithoutDuplicates() {
        val markup = articleMarkup("""<figure><img src="a" title=" Title " alt="Title"><figcaption>Credit &amp; source</figcaption></figure>""")
        val button = Jsoup.parseBodyFragment(markup.html).select(".caption-button").single()
        assertEquals("button", button.attr("role"))
        assertEquals("View caption", button.attr("aria-label"))
        assertEquals("Title\n\nCredit & source", markup.captionFor(button.attr("href"))?.caption)
    }

    @Test
    fun repeatedImageUrlsKeepTheirOwnCaptionsInsideMixedLinks() {
        val markup = articleMarkup("""<a href="https://example.org/post">Before <b><img src="a" alt="One"></b> and <img src="a" title="Two"> after</a>""")
        val body = Jsoup.parseBodyFragment(markup.html)
        assertEquals(listOf("One", "Two"), body.select(".caption-button").map { markup.captionFor(it.attr("href"))?.caption })
        assertEquals(2, body.select(".caption-frame > a[href=https://example.org/post] > img").size)
        assertEquals("Before and after", body.text())
        assertTrue(body.select("a a").isEmpty())
    }

    @Test
    fun longAndEscapedTextStaysOutOfTheControl() {
        val text = "Long &amp; &lt;caption&gt; ".repeat(100)
        val markup = articleMarkup("""<img src="first"><img src="second" alt="$text">""")
        val button = Jsoup.parseBodyFragment(markup.html).select(".caption-button").single()
        assertEquals("Long & <caption> ".repeat(100).trim(), markup.captionFor(button.attr("href"))?.caption)
        assertFalse(button.outerHtml().contains("Long"))
        for (invalid in listOf("-1", "2", "1?foo", "a", "")) {
            assertNull(markup.captionFor(CAPTION_PREFIX + invalid))
        }
        assertNull(markup.captionFor("https://example.org/1"))
    }
}
