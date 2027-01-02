package dev.rssreader.app

import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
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
            .addMigrations(folderMigration, opmlMigration, marksMigration, searchMigration)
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

    @Test fun upgradeFromBuild50PreservesOrderHistoryAndReadState() = checkUpgrade(1)

    @Test fun upgradeFromBuild53PreservesEmptyFoldersAndReadingState() = checkUpgrade(2)

    @Test fun upgradeFromBuild56PreservesLibraryAndReadHistory() = checkUpgrade(3)

    @Test fun marksPersistIndependentlyAndProtectOfflineContent() = runBlocking {
        cache("xkcd")
        val feed = dao.initialize(prefs, repo).single { it.id == "xkcd" }
        val story = repo.legacyCache(feed).single()
        val id = story.id
        dao.toggleMark(id, CollectionKind.Saved)
        dao.toggleMark(id, CollectionKind.Starred)
        assertFalse(dao.collection(CollectionKind.Saved).first().single().isRead)
        dao.markRead(listOf(ReadArticle(id)))
        dao.refresh(feed.id, listOf(story.copy(html = "Shorter")))
        db.close()
        open()
        assertEquals(story.html, dao.body(id))
        assertTrue(dao.collection(CollectionKind.Starred).first().single().isRead)
        dao.toggleMark(id, CollectionKind.Starred)
        assertTrue(dao.collection(CollectionKind.Starred).first().isEmpty())
        assertTrue(dao.history(feed.id).first().single().isRead)
        dao.markUnread(id)
        dao.unsubscribe(feed.id)
        assertFalse(dao.collection(CollectionKind.Saved).first().single().isRead)
        assertEquals(story.html, dao.body(id))
        dao.toggleMark(id, CollectionKind.Saved)
        assertEquals("", dao.body(id))
        dao.toggleMark(id, CollectionKind.Starred)
        assertTrue(dao.marks().first().isEmpty())
    }

    @Test fun collectionPagesDropRemovedItemsAndHandleRestoredSelection() {
        cache("xkcd")
        val feed = dao.initialize(prefs, repo).single { it.id == "xkcd" }
        val story = repo.legacyCache(feed).single()
        val source = listOf(story)
        val session = listOf("removed", story.id)
        assertEquals(source, readerPages(session, source, story.id))
        assertTrue(readerPages(session, source, "removed").isEmpty())
        assertTrue(readerPages(emptyList(), source, "removed").isEmpty())
        assertEquals(source, readerPages(emptyList(), source, story.id))
    }

    @Test fun upgradeFromBuild60KeepsMarksAndIndexesOldContent() = checkUpgrade(4)

    @Test fun searchUsesVisibleTextAndTracksRefreshAndDeletion() = runBlocking {
        cache("xkcd")
        val feed = dao.initialize(prefs, repo).single { it.id == "xkcd" }
        val story = repo.legacyCache(feed).single()
        val id = story.id
        dao.refresh(feed.id, listOf(story.copy(html = """<p title="hidden">HÄR &amp; <b>nu</b> 100%_</p>""")))
        assertEquals(listOf(id), dao.bodyMatches("här & nu 100%_").first())
        assertTrue(dao.bodyMatches("hidden").first().isEmpty())
        assertTrue(story.matchesSearch("old story", emptySet()))
        for (term in listOf("İstanbul", "istanbul")) {
            assertTrue(story.copy(title = "İstanbul").matchesSearch(term.searchKey(), emptySet()))
            assertTrue(searchableText("<p>İstanbul</p>").contains(term.searchKey()))
        }
        assertEquals("𐐨", searchableText("<p>𐐀</p>"))
        assertTrue(story.copy(title = "𐐀").matchesSearch("𐐨", emptySet()))
        val comic = searchableText("""<img src="comic.png" title="Tiny slits" alt="Observatory">""")
        assertTrue("tiny slits" in comic && "observatory" in comic)
        assertFalse("comic.png" in comic)
        assertTrue(story.matchesSearch("här", setOf(id)))
        val marks = setOf(ArticleMark(id, CollectionKind.Starred))
        assertEquals(listOf(ArticleFilter.All, ArticleFilter.Read, ArticleFilter.Starred),
            ArticleFilter.entries.filter { it.matches(id, setOf(id), marks) })
        assertEquals(listOf(ArticleFilter.All, ArticleFilter.Unread, ArticleFilter.Saved),
            ArticleFilter.entries.filter { it.matches(id, emptySet(), setOf(ArticleMark(id, CollectionKind.Saved))) })
        dao.refresh(feed.id, listOf(story.copy(html = "updated")))
        assertTrue(dao.bodyMatches("här").first().isEmpty())
        assertEquals(listOf(id), dao.bodyMatches("updated").first())
        dao.unsubscribe(feed.id)
        assertTrue(dao.bodyMatches("updated").first().isEmpty())
    }

    @Test fun sortingSurvivesRestartWithoutReorderingSubscriptionsOrChangingArticleState() = runBlocking {
        cache("xkcd")
        val feed = dao.initialize(prefs, repo).single { it.id == "xkcd" }
        val library = dao.library()
        val story = repo.legacyCache(feed).single()
        val undated = story.copy(id = "undated", published = null, title = "Alpha")
        val older = story.copy(id = "older", published = story.published!!.minusSeconds(10), title = "zulu")
        dao.refresh(feed.id, listOf(undated, older))
        dao.markRead(listOf(ReadArticle(story.id)))
        CollectionKind.entries.forEach { dao.toggleMark(story.id, it) }
        val history = dao.history(feed.id).first()
        val articles = history.map { it.article }
        val newest = listOf(story.id, older.id, undated.id)
        assertEquals(newest, ArticleOrder.NEWEST.arrange(articles).map { it.id })
        assertEquals(listOf(older.id, story.id, undated.id), ArticleOrder.OLDEST.arrange(articles).map { it.id })
        assertEquals(listOf(undated.id, story.id, older.id), ArticleOrder.TITLE.arrange(articles).map { it.id })
        val mixed = articles.map { it.copy(feed = if (it.id == story.id) "Zulu" else "alpha") }
        assertEquals(listOf(older.id, undated.id, story.id), ArticleOrder.FEED.arrange(mixed).map { it.id })
        assertEquals(newest, readerPages(newest, ArticleOrder.OLDEST.arrange(articles), story.id).map { it.id })
        val feeds = listOf(feed.copy(name = "Zulu"), feed.copy(name = "alpha", id = "a"))
        assertEquals(feeds.reversed(), FeedOrder.NAME.arrange(feeds))
        assertEquals(feeds, FeedOrder.REVERSE.arrange(feeds.reversed()))
        assertEquals(feeds, FeedOrder.ORIGINAL.arrange(feeds))
        prefs.edit().putString("selected_feed", feed.id).apply()
        val sorting = Sorting(FeedOrder.NAME, ArticleOrder.OLDEST)
        sorting.save(prefs)
        db.close()
        open()
        dao.initialize(prefs, repo)
        assertEquals(sorting, Sorting.load(prefs.all))
        assertEquals(feed.id, prefs.getString("selected_feed", null))
        assertEquals(library, dao.library())
        assertEquals(history, dao.history(feed.id).first())
        assertEquals(CollectionKind.entries.map { ArticleMark(story.id, it) }.toSet(), dao.marks().first().toSet())
        Sorting().save(prefs)
        assertEquals(Sorting(), Sorting.load(prefs.all))
        assertEquals(Sorting(), Sorting.load(mapOf("feed_order" to 123, "article_order" to "removed")))
    }

    @Test fun swipeSettingsDefaultOffAndPreserveLibraryAndReadingState() = runBlocking {
        assertEquals(RowSwipes(), RowSwipes.load(mapOf("row_left" to 123, "row_right" to "removed")))
        cache("xkcd")
        dao.initialize(prefs, repo)
        val library = dao.library()
        val id = dao.history("xkcd").first().single().article.id
        dao.markRead(listOf(ReadArticle(id)))
        dao.toggleMark(id, CollectionKind.Saved)
        val settings = RowSwipes(SwipeAction.STAR, SwipeAction.KEEP)
        settings.save(prefs)
        db.close()
        open()
        dao.initialize(prefs, repo)
        val restored = RowSwipes.load(prefs.all)
        assertEquals(SwipeAction.STAR, restored.direction(-80f))
        assertEquals(SwipeAction.KEEP, restored.direction(80f))
        assertEquals(library, dao.library())
        assertTrue(dao.history("xkcd").first().single().isRead)
        assertEquals(listOf(ArticleMark(id, CollectionKind.Saved)), dao.marks().first())
        RowSwipes().save(prefs)
        assertEquals(RowSwipes(), RowSwipes.load(prefs.all))
    }

    @Test fun swipeRequiresHorizontalDistanceAndOriginalDirection() {
        assertTrue(swipeReady(-10f, -72f, 4f, 72f))
        assertTrue(swipeReady(10f, 100f, -10f, 72f))
        assertFalse(swipeReady(10f, 71f, 0f, 72f))
        assertFalse(swipeReady(10f, -90f, 0f, 72f))
        assertFalse(swipeReady(10f, 95f, 100f, 72f))
        assertFalse(horizontalSwipe(5f, 60f))
    }

    @Test fun websiteDiscoveryResolvesLinksAndOnlyAddsTheChosenFeed() = runBlocking {
        cache("xkcd")
        dao.initialize(prefs, repo)
        val old = dao.history("xkcd").first().single().article.id
        dao.markRead(listOf(ReadArticle(old)))
        CollectionKind.entries.forEach { dao.toggleMark(old, it) }
        val library = dao.library()
        val page = """
            <html><head><base href="../feeds/">
              <link rel="ALTERNATE" type="application/rss+xml" href="https://xkcd.com/rss.xml"/>
              <link rel="alternate other" type="Application/Atom+XML; charset=utf-8"
                  href="news?lang=sv&amp;full=1" title="News &amp; reviews">
              <link rel="alternate" type="application/atom+xml" href="./news?lang=sv&amp;full=1#dup">
              <link rel="alternate" type="application/rss+xml" href="//other.org/feed">
            </head></html>
        """.toByteArray()
        val result = repo.identify(page, "https://short.org/", "https://example.org/blog/posts/", "News") as FeedLookup.Website
        assertEquals(listOf(
            FeedCandidate("https://xkcd.com/rss.xml", "RSS", ""),
            FeedCandidate("https://example.org/blog/feeds/news?lang=sv&full=1", "Atom", "News & reviews"),
            FeedCandidate("https://other.org/feed", "RSS", ""),
        ), result.candidates)
        assertEquals(library, dao.library())
        val url = result.candidates[1].url
        val atom = """<feed xmlns="http://www.w3.org/2005/Atom"><title>Updates</title>
            <entry><id>one</id><title>First</title><summary>Test</summary></entry></feed>"""
        val chosen = repo.identify(atom.toByteArray(), url, url, "News") as FeedLookup.Direct
        dao.subscribe(chosen.feed, chosen.articles)
        assertThrows(IllegalArgumentException::class.java) { dao.subscribe(chosen.feed.copy(id = "dup"), emptyList()) }
        db.close()
        open()
        dao.initialize(prefs, repo)
        assertEquals(library.feeds + chosen.feed, dao.library().feeds)
        assertEquals("First", dao.history(chosen.feed.id).first().single().article.title)
        assertTrue(dao.history("xkcd").first().single().isRead)
        assertEquals(CollectionKind.entries.map { ArticleMark(old, it) }.toSet(), dao.marks().first().toSet())
    }

    @Test fun discoveryRejectsInvalidLinksAndPreservesDirectRss() {
        val url = "https://example.org/"
        assertEquals(url, subscriptionUrl(" Example.org "))
        assertNull(subscriptionUrl("file:///data/app"))
        assertNull(subscriptionUrl("not a website"))
        val page = """
            <link rel="alternate" type="application/rss+xml" href="javascript:alert(1)">
            <link rel="alternate" type="application/rss+xml" href="https://user:pass@example.org/rss">
            <link rel="alternate" type="application/atom+xml" href="#fragment">
            <link rel="alternate" type="text/html" href="/page">
            <link rel="stylesheet" type="application/rss+xml" href="/style">
            <link rel="alternate" type="application/rss+xml" href="/">
        """.toByteArray()
        assertEquals(emptyList<FeedCandidate>(), (repo.identify(page, url, url, "News") as FeedLookup.Website).candidates)
        val rss = "<rss><channel><title>News</title></channel></rss>"
        assertEquals("News", (repo.identify(rss.toByteArray(), url, url, "News") as FeedLookup.Direct).feed.name)
    }

    @Test fun refreshScheduleIsOptInPersistentReplaceableAndCancelable() {
        val scheduler = context.getSystemService(android.app.job.JobScheduler::class.java)!!
        assertEquals(RefreshOptions(), RefreshOptions.load(prefs))
        assertTrue(RefreshOptions().schedule(context))
        assertNull(scheduler.getPendingJob(REFRESH_JOB))
        val options = RefreshOptions(false, RefreshInterval.HOURLY, true)
        options.save(prefs)
        assertEquals(options, RefreshOptions.load(prefs))
        assertTrue(options.schedule(context))
        assertTrue(options.schedule(context))
        val job = scheduler.getPendingJob(REFRESH_JOB)!!
        assertTrue(job.isPeriodic && job.isPersisted)
        assertEquals(3600000L, job.intervalMillis)
        assertTrue(job.requiredNetwork!!.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertTrue(options.copy(interval = RefreshInterval.QUARTER, unmetered = false).schedule(context))
        assertEquals(1, scheduler.allPendingJobs.count { it.id == REFRESH_JOB })
        val changed = scheduler.getPendingJob(REFRESH_JOB)!!
        assertEquals(900000L, changed.intervalMillis)
        assertFalse(changed.requiredNetwork!!.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertTrue(RefreshOptions().schedule(context))
        assertNull(scheduler.getPendingJob(REFRESH_JOB))
    }

    @Test fun failedPassGetsOneRetryAndSuccessResetsTheLimit() {
        assertTrue(requestRefreshRetry(prefs, true))
        assertFalse(requestRefreshRetry(prefs, true))
        assertTrue(requestRefreshRetry(prefs, true))
        assertFalse(requestRefreshRetry(prefs, false))
        assertTrue(requestRefreshRetry(prefs, true))
    }

    @Test fun partialRefreshRetainsCachedContentAndReadingStateAcrossRestart() = runBlocking {
        cache("xkcd")
        val feeds = dao.initialize(prefs, repo)
        val library = dao.library()
        val story = repo.legacyCache(feeds.single { it.id == "xkcd" }).single()
        dao.markRead(listOf(ReadArticle(story.id)))
        CollectionKind.entries.forEach { dao.toggleMark(story.id, it) }
        val errors = refreshFeeds(dao) { feed ->
            if (feed.id == "xkcd") throw java.io.IOException("offline")
            listOf(story.copy(id = feed.id + ":new", feedId = feed.id))
        }
        assertEquals(setOf("xkcd"), errors)
        db.close()
        open()
        dao.initialize(prefs, repo)
        assertEquals(library, dao.library())
        assertEquals(story.html, dao.body(story.id))
        assertTrue(dao.history("xkcd").first().single().isRead)
        assertEquals(2, dao.marks().first().size)
        assertEquals("farid:new", dao.history("farid").first().single().article.id)
    }

    @Test fun settingsRetainExistingPreferencesAndLibraryAcrossRestart() = runBlocking {
        cache("xkcd")
        dao.initialize(prefs, repo)
        val library = dao.library()
        val id = dao.history("xkcd").first().single().article.id
        dao.markRead(listOf(ReadArticle(id)))
        CollectionKind.entries.forEach { dao.toggleMark(id, it) }
        prefs.edit().putString("selected_feed", "xkcd").putStringSet("expanded_folders", setOf("Comics"))
            .putString("reader_font", "SERIF").putString("reader_size", "LARGE")
            .putString("list_density", "COMPACT").putString("feed_order", "NAME")
            .putString("article_order", "OLDEST").putString("row_left", "STAR")
            .putString("row_right", "SAVE").putBoolean("refresh_open", false)
            .putString("refresh_interval", "HOURLY").putBoolean("refresh_unmetered", true).apply()
        val original = prefs.all
        db.close()
        open()
        dao.initialize(prefs, repo)
        assertEquals(Appearance(ReadingSize.LARGE, ReadingFont.SERIF, ListDensity.COMPACT), Appearance.load(prefs.all))
        assertEquals(Sorting(FeedOrder.NAME, ArticleOrder.OLDEST), Sorting.load(prefs.all))
        assertEquals(RowSwipes(SwipeAction.STAR, SwipeAction.SAVE), RowSwipes.load(prefs.all))
        val options = RefreshOptions.load(prefs)
        assertEquals(RefreshOptions(false, RefreshInterval.HOURLY, true), options)
        assertTrue(options.description().contains("Unmetered only"))
        assertEquals("Manual only", options.copy(interval = RefreshInterval.OFF).description())
        assertEquals(original, prefs.all)
        assertEquals(library, dao.library())
        assertTrue(dao.history("xkcd").first().single().isRead)
        assertEquals(2, dao.marks().first().size)
    }

    @Test fun ageCleanupProtectsArticleStateAndHistoryAcrossRestart() = runBlocking {
        cache("xkcd")
        val feed = dao.initialize(prefs, repo).single { it.id == "xkcd" }
        val library = dao.library()
        val story = repo.legacyCache(feed).single()
        val now = story.published!!.plusSeconds(8 * 86400).toEpochMilli()
        val others = listOf("star", "saved", "unread", "open").map { story.copy(id = it) } + listOf(
            story.copy(id = "undated", published = null),
            story.copy(id = "linkless", url = null),
            story.copy(id = "boundary", published = story.published.plusSeconds(86400)),
        )
        dao.refresh(feed.id, others)
        dao.markRead((others + story).filterNot { it.id == "unread" }.map { ReadArticle(it.id) })
        dao.toggleMark("saved", CollectionKind.Saved)
        dao.toggleMark("star", CollectionKind.Starred)
        val history = dao.history(feed.id).first()
        val marks = dao.marks().first().toSet()
        prefs.edit().putString("reader_font", "SERIF").putString("cache_retention", "invalid").apply()
        assertEquals(0, dao.applyRetention(prefs, now))
        Retention.WEEK.save(prefs)
        val window = Any()
        OpenArticles.show(window, "open")
        try {
            assertEquals(1, dao.applyRetention(prefs, now))
            assertEquals(0, dao.applyRetention(prefs, now))
        } finally {
            OpenArticles.close(window)
        }
        db.close()
        open()
        dao.initialize(prefs, repo)
        assertEquals(Retention.WEEK, Retention.load(prefs))
        assertEquals(ReadingFont.SERIF, Appearance.load(prefs.all).font)
        assertEquals(library, dao.library())
        assertEquals(history, dao.history(feed.id).first())
        assertEquals(marks, dao.marks().first().toSet())
        assertEquals("", dao.body(story.id))
        assertFalse(story.id in dao.unindexedIds())
        assertFalse(story.id in dao.bodyMatches("story").first())
        for (row in others) assertEquals(row.html, dao.body(row.id))
    }

    @Test fun manualCleanupRechecksEligibilityAndRestoresNewlySavedBodyOnRefresh() = runBlocking {
        cache("xkcd")
        val feed = dao.initialize(prefs, repo).single { it.id == "xkcd" }
        val story = repo.legacyCache(feed).single()
        val rows = listOf("later", "saved", "unread", "clear").map { story.copy(id = it, published = null) }
        dao.refresh(feed.id, rows)
        dao.markRead(rows.drop(1).map { ReadArticle(it.id) })
        val preview = dao.cachePreview()
        assertEquals(setOf("saved", "unread", "clear"), preview)
        dao.toggleMark("saved", CollectionKind.Saved)
        dao.markUnread("unread")
        dao.markRead(listOf(ReadArticle("later")))
        assertEquals(1, dao.clearCache(null, preview))
        assertEquals("", dao.body("clear"))
        for (id in listOf("saved", "later", "unread")) assertEquals(story.html, dao.body(id))
        dao.toggleMark("clear", CollectionKind.Saved)
        dao.refresh(feed.id, rows.map { it.copy(html = "updated") })
        assertEquals("updated", dao.body("clear"))
        assertEquals(story.html, dao.body("saved"))
        assertTrue("clear" in dao.bodyMatches("updated").first())
    }

    @Test fun cleanupRollsBackWhenAnEarlierCandidateOpensDuringThePass() = runBlocking {
        cache("xkcd")
        val feed = dao.initialize(prefs, repo).single { it.id == "xkcd" }
        val story = repo.legacyCache(feed).single()
        dao.refresh(feed.id, listOf(story.copy(id = "another")))
        dao.markRead(listOf(ReadArticle(story.id), ReadArticle("another")))
        val preview = dao.cachePreview()
        assertEquals(2, preview.size)
        val window = Any()
        val openDuringScan = object : Set<String> by preview {
            var first: String? = null
            override fun contains(element: String): Boolean {
                if (first == null) first = element else OpenArticles.show(window, first!!)
                return element in preview
            }
        }
        try {
            assertEquals(0, dao.clearCache(null, openDuringScan))
            for (id in preview) assertEquals(story.html, dao.body(id))
            assertEquals(preview, dao.bodyMatches("story").first().toSet())
        } finally {
            OpenArticles.close(window)
        }
    }

    private fun checkUpgrade(version: Int) = runBlocking {
        db.close()
        val schema = JSONObject(File("schemas/dev.rssreader.app.ReaderDatabase/$version.json").readText())
            .getJSONObject("database").getJSONArray("entities")
        context.openOrCreateDatabase("test.db", Context.MODE_PRIVATE, null).use { old ->
            for (i in 0 until schema.length()) {
                val entity = schema.getJSONObject(i)
                val table = entity.getString("tableName")
                fun create(sql: String) = old.execSQL(sql.replace("\${TABLE_NAME}", table))
                create(entity.getString("createSql"))
                entity.optJSONArray("indices")?.let { indices ->
                    for (j in 0 until indices.length()) create(indices.getJSONObject(j).getString("createSql"))
                }
            }
            old.execSQL("INSERT INTO imports VALUES ('preferences-v1')")
            old.execSQL("INSERT INTO subscriptions VALUES (0,'z','Site','Work','https://z.org'),(3,'a','Blog','Art','https://a.org'),(5,'b','News','Work','https://b.org')")
            old.execSQL("INSERT INTO articles(id,feedId,feed,title,snippet,html) VALUES ('z:1','z','Site','Title','Intro','Body')")
            old.execSQL("INSERT INTO read_articles VALUES ('z:1')")
            if (version >= 2) old.execSQL("INSERT INTO folders(name, position) VALUES ('Work',0),('Empty',1),('Art',2)")
            if (version == 4) old.execSQL("INSERT INTO article_marks VALUES ('z:1','Saved'),('z:1','Starred')")
            old.version = version
        }
        open()
        assertEquals(listOf("z", "a", "b"), dao.initialize(prefs, repo).map { it.id })
        assertEquals(if (version >= 2) listOf("Work", "Empty", "Art") else listOf("Work", "Art"), dao.folderNames())
        assertEquals(listOf("z", "b", "a"), dao.library().feeds.map { it.id })
        assertTrue(dao.history("z").first().single().isRead)
        assertEquals("Body", dao.body("z:1"))
        dao.unindexedIds().forEach(dao::indexExisting)
        assertEquals(listOf("z:1"), dao.bodyMatches("body").first())
        assertEquals("z:1", dao.history(null).first().single().article.id)
        if (version == 4) assertEquals(2, dao.marks().first().size)
        Unit
    }

    @Test fun renameMoveAndDeletePreserveIdentityAndLateRefreshUsesNewName() = runBlocking {
        cache("xkcd")
        val feed = dao.initialize(prefs, repo).single { it.id == "xkcd" }
        val old = repo.legacyCache(feed)
        dao.markRead(listOf(ReadArticle(old.single().id)))
        dao.renameFeed(feed.id, "  Cartoon  ")
        dao.renameFolder("Comics", "Fun")
        dao.createFolder("Later")
        dao.deleteFolder("Fun", "Later")
        dao.refresh(feed.id, old)
        db.close()
        open()
        assertEquals(feed.copy(category = "Later", name = "Cartoon"), dao.library().feeds.single { it.id == feed.id })
        val row = dao.history(feed.id).first().single()
        assertEquals("Cartoon", row.article.feed)
        assertTrue(row.isRead)
        assertEquals(old.single().html, dao.body(row.article.id))
        assertFalse("Fun" in dao.folderNames())
    }

    @Test fun emptyFoldersSurviveMovesUnsubscribesAndRestart() {
        dao.initialize(prefs, repo)
        dao.move("xkcd", "New")
        dao.unsubscribe("xkcd")
        dao.createFolder("Empty")
        dao.renameFolder("Empty", "Renamed")
        db.close()
        open()
        assertTrue(dao.folderNames().containsAll(listOf("New", "Comics", "Renamed")))
        dao.deleteFolder("Renamed", null)
        assertFalse("Renamed" in dao.folderNames())
    }

    @Test fun invalidChangesLeaveLibraryUntouched() {
        dao.initialize(prefs, repo)
        val before = dao.library()
        assertThrows(IllegalArgumentException::class.java) { dao.createFolder(" comics ") }
        assertThrows(IllegalArgumentException::class.java) { dao.renameFolder("Comics", "GAMING") }
        assertThrows(IllegalArgumentException::class.java) { dao.renameFeed("xkcd", " ") }
        assertThrows(IllegalStateException::class.java) { dao.deleteFolder("Comics", null) }
        assertThrows(IllegalArgumentException::class.java) { dao.deleteFolder("Comics", "Missing") }
        assertEquals(before, dao.library())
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
        dao.move(feed.id, "Moved")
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

    @Test fun changesApplyToCurrentRowsWithoutRestoringDeletedFeeds() {
        val feeds = dao.initialize(prefs, repo)
        dao.unsubscribe(feeds[0].id)
        dao.unsubscribe(feeds[1].id)
        dao.move(feeds[0].id, "Other")
        val added = legacyFeeds(custom).single()
        dao.subscribe(added, emptyList())
        assertEquals(feeds.drop(2) + added, dao.subscriptions().map { it.feed })
    }

    @Test fun sameIdRefreshUpdatesAnOpenArticle() = runBlocking {
        cache("xkcd")
        dao.initialize(prefs, repo)
        val article = dao.history("xkcd").first().single().article
        val updated = withTimeout(10000) {
            dao.observeBody(article.id).onEach { html ->
                if (html.contains("Story")) dao.refresh("xkcd", listOf(article.copy(html = "Updated")))
            }.first { it == "Updated" }
        }
        assertEquals("Updated", updated)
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
        dao.unsubscribe(feed.id)
        dao.refresh(feed.id, articles)
        assertTrue(dao.initialize(prefs, repo).isEmpty())
        assertTrue(dao.history(feed.id).first().isEmpty())
    }

    @Test fun opmlIsAdditiveAndRoundTripsAfterRestart() = runBlocking {
        cache("xkcd")
        val feed = dao.initialize(prefs, repo).single { it.id == "xkcd" }
        dao.markRead(listOf(ReadArticle("xkcd:old")))
        dao.renameFeed(feed.id, "Cartoon")
        val before = dao.library()
        val doc = readOpml("""
            <opml version="2.0"><body>
              <outline text="Nyheter &amp; sport">
                <outline text="Empty"/>
                <outline text="Local">
                  <outline text="Replacement" xmlUrl="${feed.url}"/>
                  <outline title="Malmö" xmlUrl="https://EXAMPLE.org/feed?a=1&amp;b=2"/>
                </outline>
              </outline>
              <outline xmlUrl="https://example.org/feed?a=1&amp;b=2#top"/>
              <outline xmlUrl="file:///missing"/>
              <outline xmlUrl="http://example.org/other"/>
            </body></opml>
        """.byteInputStream())
        val preview = dao.previewOpml(doc)
        assertEquals(2, preview.duplicates)
        assertEquals(1, preview.skipped)
        assertEquals(before, dao.library())
        val added = dao.importOpml(doc)
        assertEquals("https://example.org/other", added.feeds.last().url)
        assertEquals(listOf("Nyheter & sport › Local", "Unfiled"), added.feeds.map { it.category })
        db.close()
        open()
        dao.initialize(prefs, repo)
        assertEquals(before.feeds + added.feeds, dao.library().feeds)
        assertTrue(dao.history(feed.id).first().single().isRead)
        assertTrue(dao.importOpml(doc).feeds.isEmpty())
        dao.renameFolder("Nyheter & sport", "A & B")
        val (folders, feeds) = dao.exportOpml()
        val copy = readOpml(exportBytes(folders, feeds).inputStream())
        assertTrue(listOf("A & B", "Empty") in copy.folders)
        assertEquals(listOf("A & B", "Local"), copy.feeds.single { it.title == "Malmö" }.path)
        assertEquals(feeds.map { it.url }.toSet(), copy.feeds.map { it.url }.toSet())
        assertTrue(dao.previewOpml(copy).folders.isEmpty())
        assertTrue(dao.previewOpml(copy).feeds.isEmpty())
    }

    @Test fun largeExportIncludesTheExtraUnfiledOutline() {
        val folders = listOf(Folder("Unfiled", 0))
        val feeds = List(10_000) { FeedSource("$it", "Site", "Unfiled", "https://example.org/$it") }
        val data = exportBytes(folders, feeds)
        assertEquals(10_000, readOpml(data.inputStream()).feeds.size)
        assertThrows(OpmlLimitException::class.java) {
            exportBytes(folders, feeds.map { it.copy(name = "a".repeat(550)) })
        }
    }

    @Test fun invalidOpmlIsRejectedBeforeImport() {
        for (xml in listOf(
            "<rss/>", "<opml/>", "<opml><body><outline>",
            "<!DOCTYPE opml SYSTEM 'file:///missing'><opml><body/></opml>",
            "<opml><body>" + "<outline>".repeat(100) + "</outline>".repeat(100) + "</body></opml>",
            "<opml><body/></opml>" + " ".repeat(5 * 1024 * 1024),
        )) assertThrows(Exception::class.java) { readOpml(xml.byteInputStream()) }
    }
}
