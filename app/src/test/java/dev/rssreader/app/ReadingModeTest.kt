package dev.rssreader.app

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class ReadingModeTest {
    private val url = "https://example.org/news/story"

    @Test
    fun placeholderUsesSrcsetAndPreservesCommaInUrl() {
        val result = extractReadingMode(
            """<article><p>This story contains an image from the publisher.</p>
                <img src="/placeholder.gif" data-srcset="/small.jpg 400w, /image/upload/w_800,c_fill/photo.jpg 800w"></article>""",
            url, "Story",
        )
        assertEquals("https://example.org/image/upload/w_800,c_fill/photo.jpg", Jsoup.parseBodyFragment(result).selectFirst("img")?.attr("src"))
    }

    @Test
    fun existingImageIsPreservedOverStaleLazyMetadata() {
        val result = extractReadingMode(
            """<article><p>This story contains an image from the publisher.</p>
                <img src="/current.jpg" data-src="/stale.jpg"></article>""", url, "Story",
        )
        assertEquals("https://example.org/current.jpg", Jsoup.parseBodyFragment(result).selectFirst("img")?.attr("src"))
    }

    @Test
    fun explicitBodyPreservesStructureAndLazyImage() {
        val result = extractReadingMode(
            """<main><article><h1>Story</h1>
                <div itemprop="articleBody"><p>This article explains a new technical discovery.</p>
                <figure><img src="data:image/gif;base64,abc" data-src="/photos/discovery.jpg" alt="Discovery">
                <figcaption>Photo credit</figcaption></figure>
                <h2>Details</h2><pre>sample command</pre>
                <div class="related-articles">Unrelated headlines</div></div></article></main>""",
            url, "Story",
        )
        val body = Jsoup.parseBodyFragment(result)
        assertEquals("https://example.org/photos/discovery.jpg", body.selectFirst("img")?.attr("src"))
        assertEquals("Photo credit", body.selectFirst("figcaption")?.text())
        assertEquals("sample command", body.selectFirst("pre")?.text())
        assertFalse(body.text().contains("Unrelated headlines"))
    }

    @Test
    fun shortSemanticArticleIsAcceptedAndDuplicateTitleRemoved() {
        val result = extractReadingMode(
            "<article><h1>Story</h1><p>A small but meaningful news item.</p></article>", url, "Story",
        )
        assertEquals("A small but meaningful news item.", Jsoup.parseBodyFragment(result).text())
    }

    @Test
    fun genericParagraphContainerWorksWithoutSemanticMarkup() {
        val result = extractReadingMode(
            """<div><nav><a href="/news">Other pages</a></nav>
                <div class="content">
                <p>The team has announced a new graphics processor designed for low-power systems.</p>
                <p>Early evaluations indicate that it performs well in a range of desktop workloads.</p>
                </div></div>""", url, "Story",
        )
        assertTrue(result.contains("graphics processor"))
        assertTrue(result.contains("desktop workloads"))
        assertFalse(result.contains("Other pages"))
    }

    @Test
    fun comicAndImageCaptionSurvive() {
        val result = extractReadingMode(
            """<div id="comic"><img src="//imgs.xkcd.com/comics/example.png" title="Hidden joke"></div>""",
            "https://xkcd.com/123/", "Comic",
        )
        val image = Jsoup.parseBodyFragment(result).selectFirst("img")
        assertEquals("https://imgs.xkcd.com/comics/example.png", image?.attr("src"))
        assertEquals("Hidden joke", image?.attr("title"))
    }

    @Test
    fun browserChallengeIsNotAnArticle() {
        val error = assertThrows(ReadingModeException::class.java) {
            extractReadingMode("<title>Just a moment...</title><form id='challenge-form'></form>", url, "Story")
        }
        assertTrue(error.message.orEmpty().contains("verification"))
    }

    @Test
    fun linkOnlyListsAreNotArticles() {
        assertThrows(ReadingModeException::class.java) {
            extractReadingMode(
                """<main><div><p><a href="/a">A long link to some unrelated story with many different words.</a></p>
                    <p><a href="/b">Another long headline that points to a different article altogether.</a></p></div></main>""",
                url, "Story",
            )
        }
    }

    @Test
    fun hiddenElementsAreExcluded() {
        val result = extractReadingMode(
            """<article><p>This is the article visible to the reader today.</p>
                <div style="display: none"><p>Hidden content</p></div></article>""", url, "Story",
        )
        assertFalse(result.contains("Hidden content"))
    }
}
