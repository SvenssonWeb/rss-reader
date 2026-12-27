package dev.rssreader.app

import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReaderDatabaseTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("reading", Context.MODE_PRIVATE)
    private val folder get() = File(context.filesDir, "feeds").apply { mkdirs() }
    private val repo get() = FeedRepository(folder)
    private val custom = """[{"id":"custom","name":"My feed","category":"Tech","url":"https://example.org/rss"}]"""
    private lateinit var db: ReaderDatabase
    private val dao get() = db.reader()

    @Before fun open() {
        db = Room.databaseBuilder(context, ReaderDatabase::class.java, "test.db")
            .allowMainThreadQueries().build()
    }

    @After fun close() {
        db.close()
        context.deleteDatabase("test.db")
    }

    private fun cache(id: String) {
        File(folder, "$id.xml").writeText("""
            <rss><channel><item><guid>old</guid><title>Old story</title>
            <pubDate>Mon, 21 Dec 2026 12:00:00 GMT</pubDate>
            <description><![CDATA[<p>Story</p><img src="https://example.org/image.jpg">]]></description>
            <link>https://example.org/old</link></item></channel></rss>
        """.trimIndent())
    }

    @Test fun importRefreshAndReopenPreserveHistoryAndReadState() = runBlocking {
        prefs.edit().putString("subscriptions", custom)
            .putStringSet("read", setOf("custom:old", "custom:later"))
            .putString("selected_feed", "custom").putStringSet("reading_mode_feeds", setOf("custom")).commit()
        cache("custom")
        val feed = dao.initialize(prefs, repo).single()
        val old = dao.history(feed.id).first().single()
        assertTrue(old.isRead)
        assertTrue(dao.body(old.article.id).contains("Story"))
        assertEquals("custom:old", old.article.id)
        assertEquals("https://example.org/image.jpg", old.article.listImage?.previewUrl)
        assertEquals("2026-12-21T12:00:00Z", old.article.published.toString())
        val later = old.article.copy(id = "custom:later", title = "Later")
        dao.refresh(feed.id, listOf(later))
        dao.refresh(feed.id, listOf(later.copy(title = "Updated")))
        dao.refresh(feed.id, emptyList())
        assertTrue(dao.history(feed.id).first().all { it.isRead })
        dao.markUnread(old.article.id)
        dao.replaceSubscriptions(listOf(feed.copy(category = "Moved")), emptyList())
        db.close()
        open()
        assertEquals("Moved", dao.initialize(prefs, repo).single().category)
        val rows = dao.history(feed.id).first().associateBy { it.article.id }
        assertEquals(2, rows.size)
        assertEquals(old.copy(isRead = false), rows[old.article.id])
        assertTrue(dao.body(old.article.id).contains("Story"))
        assertEquals("Updated", rows[later.id]?.article?.title)
        assertEquals(listOf(FeedCount("custom", 1)), dao.unreadCounts().first())
        assertEquals("custom", prefs.getString("selected_feed", null))
        assertEquals(setOf("custom"), prefs.getStringSet("reading_mode_feeds", null))
        assertEquals(custom, prefs.getString("subscriptions", null))
        assertTrue(File(folder, "custom.xml").exists())
    }

    @Test fun olderCustomFeedListAppendsToStartersInOrder() {
        prefs.edit().putString("custom_feeds", custom).commit()
        val feeds = dao.initialize(prefs, repo)
        assertEquals(starterFeeds.map { it.id } + "custom", feeds.map { it.id })
    }

    @Test fun explicitlyEmptySubscriptionsStayEmpty() {
        prefs.edit().putString("subscriptions", "[]").putString("custom_feeds", custom).commit()
        assertTrue(dao.initialize(prefs, repo).isEmpty())
        assertTrue(dao.imported())
    }

    @Test fun largeArticleAndReadFlagsStayIndependentAcrossFeeds() = runBlocking {
        val feeds = dao.initialize(prefs, repo).take(2)
        val html = "a".repeat(199999) + "📖" + "b".repeat(2100000)
        for (feed in feeds) {
            dao.refresh(feed.id, listOf(Article("${feed.id}:same", feed.id, feed.name, null,
                "Title", "Summary", html, null, null, null, null)))
        }
        dao.markRead(listOf(ReadArticle("${feeds.first().id}:same")))
        val first = dao.history(feeds.first().id).first().single()
        assertTrue(first.isRead)
        assertEquals("", first.article.html)
        assertEquals(html, dao.body(first.article.id))
        assertFalse(dao.history(feeds.last().id).first().single().isRead)
    }

    @Test fun invalidSubscriptionDataIsNeverCommittedAsAnEmptyLibrary() {
        prefs.edit().putString("subscriptions", "invalid").commit()
        assertThrows(org.json.JSONException::class.java) { dao.initialize(prefs, repo) }
        assertFalse(dao.imported())
        assertEquals("invalid", prefs.getString("subscriptions", null))
    }

    @Test fun failedImportRollsBackAndCanRetry() {
        prefs.edit().putString("subscriptions", custom).commit()
        File(folder, "custom.xml").writeText("<html/>")
        assertThrows(java.io.IOException::class.java) { dao.initialize(prefs, repo) }
        assertFalse(dao.imported())
        assertTrue(dao.subscriptions().isEmpty())
        cache("custom")
        assertEquals("custom", dao.initialize(prefs, repo).single().id)
    }

    @Test fun optionalRecoverySkipsOnlyBrokenCacheAndKeepsOriginals() = runBlocking {
        prefs.edit().putString("custom_feeds", custom).commit()
        cache("xkcd")
        val broken = File(folder, "custom.xml").apply { writeText("<html/>") }
        val feeds = dao.initialize(prefs, repo, skipBrokenCaches = true)
        assertEquals(starterFeeds.size + 1, feeds.size)
        assertEquals("Old story", dao.history("xkcd").first().single().article.title)
        assertEquals("<html/>", broken.readText())
    }

    @Test fun unsubscribeCannotBeUndoneByDelayedRefreshOrLegacyData() = runBlocking {
        prefs.edit().putString("subscriptions", custom).commit()
        cache("custom")
        val feed = dao.initialize(prefs, repo).single()
        val articles = dao.history(feed.id).first().map { it.article }
        dao.replaceSubscriptions(emptyList(), emptyList())
        dao.refresh(feed.id, articles)
        assertTrue(dao.initialize(prefs, repo).isEmpty())
        assertTrue(dao.history(feed.id).first().isEmpty())
    }
}
