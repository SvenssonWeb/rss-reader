package dev.rssreader.app

import org.jsoup.Jsoup
import android.content.Context
import android.content.SharedPreferences
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

@Entity(tableName = "subscriptions", primaryKeys = ["id"])
internal data class Subscription(val position: Int, @Embedded val feed: FeedSource)

@Entity(tableName = "folders")
internal data class Folder(
    @PrimaryKey val name: String,
    val position: Int,
    val parent: String? = null,
    val leaf: String? = null,
)

internal val opmlMigration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE folders ADD COLUMN parent TEXT")
        db.execSQL("ALTER TABLE folders ADD COLUMN leaf TEXT")
    }
}

internal data class Library(val folders: List<String>, val feeds: List<FeedSource>)

internal val folderMigration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE folders (name TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL)")
        db.execSQL("INSERT INTO folders(name, position) SELECT category, MIN(position) FROM subscriptions GROUP BY category")
    }
}

// A read ID may predate the oldest article in the last XML snapshot.
@Entity(tableName = "read_articles")
internal data class ReadArticle(@PrimaryKey val articleId: String)

internal enum class CollectionKind { Starred, Saved }

@Entity(tableName = "article_marks", primaryKeys = ["articleId", "kind"])
internal data class ArticleMark(val articleId: String, val kind: CollectionKind)

internal val marksMigration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE article_marks (articleId TEXT NOT NULL, kind TEXT NOT NULL, PRIMARY KEY(articleId, kind))")
    }
}

@Entity(tableName = "search_bodies", foreignKeys = [
    ForeignKey(entity = Article::class, parentColumns = ["id"], childColumns = ["articleId"], onDelete = ForeignKey.CASCADE)
])
internal data class SearchBody(@PrimaryKey val articleId: String, val content: String)

// Use simple case mapping consistently, including dotted I and final sigma.
internal fun String.searchKey(): String = buildString(length) {
    var index = 0
    while (index < this@searchKey.length) {
        val point = this@searchKey.codePointAt(index)
        appendCodePoint(Character.toLowerCase(Character.toUpperCase(point)))
        index += Character.charCount(point)
    }
}

internal fun searchableText(html: String): String {
    val document = Jsoup.parseBodyFragment(html)
    return buildString {
        append(document.text())
        // The reader also shows image titles and alternative text in View caption.
        for (image in document.select("img[src]")) {
            append('\n').append(image.attr("title")).append('\n').append(image.attr("alt"))
        }
    }.searchKey()
}

internal data class IndexedArticle(val article: Article, val body: SearchBody)
internal fun prepareArticles(rows: List<Article>) =
    rows.map { IndexedArticle(it, SearchBody(it.id, searchableText(it.html))) }

internal val searchMigration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE search_bodies (articleId TEXT NOT NULL PRIMARY KEY, content TEXT NOT NULL,
            FOREIGN KEY(articleId) REFERENCES articles(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
    }
}

@Entity(tableName = "imports")
internal data class CompletedImport(@PrimaryKey val name: String = "preferences-v1")

internal data class FeedCount(val feedId: String, val unread: Int)
internal data class ArticleState(@Embedded val article: Article, val isRead: Boolean)

internal class PublicationDates {
    @TypeConverter fun encode(date: Instant?): Long? = date?.toEpochMilli()
    @TypeConverter fun decode(value: Long?): Instant? = value?.let(Instant::ofEpochMilli)
}

@Dao
internal abstract class ReaderDao {
    @Query("SELECT * FROM subscriptions ORDER BY position")
    abstract fun subscriptions(): List<Subscription>

    @Query("SELECT EXISTS(SELECT 1 FROM imports WHERE name = 'preferences-v1')")
    abstract fun imported(): Boolean

    @Insert abstract fun finishImport(marker: CompletedImport)
    @Insert abstract fun insertSubscriptions(rows: List<Subscription>)
    @Upsert protected abstract fun storeRows(rows: List<Article>)
    @Upsert protected abstract fun storeBody(row: SearchBody)

    private fun storeArticles(rows: List<IndexedArticle>) {
        storeRows(rows.map { it.article })
        rows.forEach { storeBody(it.body) }
    }

    // Only upgraded libraries need backfilling. Keep transactions short and HTML out of list cursors.
    @Query("SELECT id FROM articles WHERE html != '' AND id NOT IN (SELECT articleId FROM search_bodies)")
    abstract fun unindexedIds(): List<String>

    @Query("""INSERT OR IGNORE INTO search_bodies(articleId, content)
        SELECT id, :content FROM articles WHERE id = :id AND html != ''""")
    protected abstract fun fillMissing(id: String, content: String)

    fun indexExisting(id: String) {
        fillMissing(id, searchableText(body(id)))
    }

    @Query("SELECT articleId FROM search_bodies WHERE instr(content, :term) > 0")
    abstract fun bodyMatches(term: String): Flow<List<String>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun markRead(rows: List<ReadArticle>)
    @Query("DELETE FROM read_articles WHERE articleId = :id") abstract fun markUnread(id: String)

    @Query("SELECT * FROM article_marks")
    abstract fun marks(): Flow<List<ArticleMark>>

    @Query("INSERT OR IGNORE INTO article_marks(articleId, kind) SELECT id, :kind FROM articles WHERE id = :id")
    protected abstract fun addMark(id: String, kind: CollectionKind)

    @Query("DELETE FROM article_marks WHERE articleId = :id AND kind = :kind")
    protected abstract fun removeMark(id: String, kind: CollectionKind): Int

    @Query("""DELETE FROM articles WHERE id = :id AND feedId NOT IN (SELECT id FROM subscriptions)
        AND id NOT IN (SELECT articleId FROM article_marks)""")
    protected abstract fun discardOrphan(id: String)

    @Transaction
    open fun toggleMark(id: String, kind: CollectionKind) {
        if (removeMark(id, kind) == 0) addMark(id, kind) else discardOrphan(id)
    }

    @Query("""SELECT a.id, a.feedId, COALESCE(s.name, a.feed) AS feed, a.published, a.title, a.snippet, '' AS html,
        a.url, a.author, a.discussionUrl, a.thumbnailUrl, a.previewUrl, r.articleId IS NOT NULL AS isRead
        FROM article_marks m JOIN articles a ON m.articleId = a.id
        LEFT JOIN subscriptions s ON a.feedId = s.id
        LEFT JOIN read_articles r ON a.id = r.articleId
        WHERE m.kind = :kind ORDER BY a.published DESC, a.rowid ASC""")
    abstract fun collection(kind: CollectionKind): Flow<List<ArticleState>>

    // Never discard the only copy of a linkless story. A null cutoff is manual cleanup.
    @Query("""SELECT a.id FROM articles a JOIN read_articles r ON r.articleId = a.id
        WHERE a.url IS NOT NULL AND a.html != ''
        AND (:before IS NULL OR a.published < :before)
        AND NOT EXISTS (SELECT 1 FROM article_marks m WHERE m.articleId = a.id)""")
    protected abstract fun eligibleCacheIds(before: Long?): List<String>

    @Query("UPDATE articles SET html = '' WHERE id IN (:ids)")
    protected abstract fun clearBodies(ids: List<String>): Int

    @Query("DELETE FROM search_bodies WHERE articleId IN (:ids)")
    protected abstract fun clearIndex(ids: List<String>)

    fun cachePreview(): Set<String> = eligibleCacheIds(null).filterNotTo(hashSetOf(), OpenArticles::contains)

    private class CleanupInterrupted : RuntimeException()

    fun clearCache(before: Long?, confirmed: Set<String>): Int = try {
        clearCacheTransaction(before, confirmed)
    } catch (_: CleanupInterrupted) {
        // Room rolled back both tables. Leave cleanup for the next pass.
        0
    }

    @Transaction
    protected open fun clearCacheTransaction(before: Long?, confirmed: Set<String>): Int {
        // Recheck read state and marks inside the write transaction, even after a preview.
        val eligible = eligibleCacheIds(before).filter {
            (before != null || it in confirmed) && !OpenArticles.contains(it)
        }
        val cleared = eligible.chunked(500).sumOf { ids ->
            clearIndex(ids)
            clearBodies(ids)
        }
        // A window can open while earlier batches are being written. Abort before
        // committing any changes if a reader picked one of these articles.
        if (eligible.isNotEmpty() && OpenArticles.intersects(eligible.toHashSet())) throw CleanupInterrupted()
        return cleared
    }

    // Keep HTML out of the list cursor, including when a read flag changes.
    @Query("""SELECT a.id, a.feedId, COALESCE(s.name, a.feed) AS feed, a.published, a.title, a.snippet, '' AS html,
        a.url, a.author, a.discussionUrl, a.thumbnailUrl, a.previewUrl, r.articleId IS NOT NULL AS isRead
        FROM articles a LEFT JOIN subscriptions s ON a.feedId = s.id
        LEFT JOIN read_articles r ON a.id = r.articleId
        WHERE :feedId IS NULL OR a.feedId = :feedId ORDER BY a.published DESC, a.rowid ASC""")
    abstract fun history(feedId: String?): Flow<List<ArticleState>>

    // Room emits again when the table changes, even for an update to the same ID.
    @Query("SELECT id FROM articles WHERE id = :id")
    abstract fun observeArticle(id: String): Flow<String?>

    fun observeBody(id: String): Flow<String> = observeArticle(id).map {
        withContext(Dispatchers.IO) { body(id) }
    }

    // A feed may contain a single entry larger than Android's cursor window.
    @Query("SELECT substr(html, :start, 200000) FROM articles WHERE id = :id")
    abstract fun bodyPart(id: String, start: Int): String?

    @Transaction
    open fun body(id: String): String = buildString {
        var start = 1
        while (true) {
            val part = bodyPart(id, start) ?: break
            append(part)
            if (part.length < 200000) break
            start += 200000
        }
    }

    @Query("""SELECT a.feedId, COUNT(*) AS unread
        FROM articles a LEFT JOIN read_articles r ON a.id = r.articleId
        WHERE r.articleId IS NULL AND a.feedId IN (SELECT id FROM subscriptions) GROUP BY a.feedId""")
    abstract fun unreadCounts(): Flow<List<FeedCount>>

    @Query("SELECT EXISTS(SELECT 1 FROM subscriptions WHERE id = :feedId)")
    abstract fun subscribed(feedId: String): Boolean

    @Query("""SELECT a.id FROM articles a JOIN article_marks m ON m.articleId = a.id
        WHERE a.feedId = :feedId AND m.kind = 'Saved' AND a.html != ''""")
    protected abstract fun savedIds(feedId: String): List<String>

    fun refresh(feedId: String, articles: List<Article>) = refreshPrepared(feedId, prepareArticles(articles))

    @Transaction
    open fun refreshPrepared(feedId: String, articles: List<IndexedArticle>) {
        // A slow response must not recreate history after unsubscribe.
        if (subscribed(feedId)) {
            val pinned = savedIds(feedId).toHashSet()
            storeArticles(articles.filterNot { it.article.id in pinned })
        }
    }

    @Query("DELETE FROM subscriptions WHERE id = :id") abstract fun deleteSubscription(id: String)
    @Query("DELETE FROM articles WHERE feedId = :id AND id NOT IN (SELECT articleId FROM article_marks)") abstract fun deleteHistory(id: String)
    @Query("SELECT name FROM folders ORDER BY position")
    abstract fun folderNames(): List<String>

    @Query("SELECT * FROM folders ORDER BY position")
    abstract fun folderRows(): List<Folder>

    @Insert protected abstract fun insertFolders(rows: List<Folder>)

    @Transaction
    open fun previewOpml(doc: OpmlDocument): OpmlImport =
        planOpml(doc, folderRows(), subscriptions().map { it.feed })

    @Transaction
    open fun importOpml(doc: OpmlDocument): OpmlImport {
        val plan = previewOpml(doc)
        val next = (subscriptions().lastOrNull()?.position ?: -1) + 1
        insertFolders(plan.folders)
        insertSubscriptions(plan.feeds.mapIndexed { index, feed -> Subscription(next + index, feed) })
        return plan
    }

    @Transaction
    open fun exportOpml(): Pair<List<Folder>, List<FeedSource>> =
        folderRows() to subscriptions().map { it.feed }

    @Transaction
    open fun library(): Library {
        val folders = folderNames()
        val byFolder = subscriptions().groupBy { it.feed.category }
        return Library(folders, folders.flatMap { name -> byFolder[name].orEmpty().map { it.feed } })
    }

    @Query("INSERT INTO folders(name, position) SELECT :name, COALESCE(MAX(position), -1) + 1 FROM folders")
    protected abstract fun insertFolder(name: String)

    @Query("UPDATE folders SET name = :new, parent = :parent, leaf = :leaf WHERE name = :old")
    protected abstract fun changeFolderName(old: String, new: String, parent: String?, leaf: String?): Int

    @Query("UPDATE subscriptions SET category = :destination WHERE category = :source")
    protected abstract fun moveContents(source: String, destination: String)

    @Query("DELETE FROM folders WHERE name = :name AND NOT EXISTS (SELECT 1 FROM subscriptions WHERE category = :name)")
    protected abstract fun removeEmptyFolder(name: String): Int

    @Query("UPDATE subscriptions SET category = :folder WHERE id = :id")
    protected abstract fun moveFeed(id: String, folder: String)

    @Query("UPDATE subscriptions SET name = :name WHERE id = :id")
    protected abstract fun changeFeedName(id: String, name: String): Int

    @Transaction
    open fun renameFeed(id: String, name: String) {
        require(name.isNotBlank())
        check(changeFeedName(id, name.trim()) == 1)
    }

    @Transaction
    open fun createFolder(name: String) {
        val clean = name.trim()
        require(clean.isNotEmpty() && folderNames().none { it.equals(clean, ignoreCase = true) })
        insertFolder(clean)
    }

    @Transaction
    open fun renameFolder(old: String, name: String): Map<String, String> {
        val changes = mutableMapOf<String, String>()
        val clean = name.trim()
        require(clean.isNotEmpty() && folderNames().none { it != old && it.equals(clean, ignoreCase = true) })
        val rows = folderRows()
        val current = rows.single { it.name == old }
        val children = rows.groupBy { it.parent }
        val names = rows.mapTo(mutableSetOf()) { it.name.lowercase() }
        fun rename(row: Folder, parent: String?, label: String) {
            val next = if (parent == null) label else "$parent › $label"
            names.remove(row.name.lowercase())
            require(names.add(next.lowercase()))
            check(changeFolderName(row.name, next, parent, label.takeIf { parent != null }) == 1)
            changes[row.name] = next
            moveContents(row.name, next)
            children[row.name].orEmpty().forEach { rename(it, next, checkNotNull(it.leaf)) }
        }
        val label = current.parent?.let { clean.removePrefix("$it › ").trim() } ?: clean
        require(label.isNotBlank())
        rename(current, current.parent, label)
        return changes
    }

    @Transaction
    open fun deleteFolder(name: String, destination: String?) {
        if (destination != null) {
            require(destination != name && destination in folderNames())
            moveContents(name, destination)
        }
        check(removeEmptyFolder(name) == 1)
        // Keep subfolders (and their feeds) as independent folders after removing a parent.
        folderRows().filter { it.parent == name }.forEach {
            changeFolderName(it.name, it.name, null, null)
        }
    }

    private fun ensureFolder(name: String) {
        if (name !in folderNames()) {
            require(name == name.trim())
            createFolder(name)
        }
    }

    @Transaction
    open fun move(id: String, folder: String) {
        if (!subscribed(id)) return
        ensureFolder(folder)
        moveFeed(id, folder)
    }

    @Transaction
    open fun unsubscribe(id: String) {
        deleteSubscription(id)
        deleteHistory(id)
    }

    @Transaction
    open fun subscribe(feed: FeedSource, initial: List<Article>) {
        val existing = subscriptions()
        require(existing.none { normalizeFeedUrl(it.feed.url) == normalizeFeedUrl(feed.url) })
        ensureFolder(feed.category)
        insertSubscriptions(listOf(Subscription((existing.lastOrNull()?.position ?: -1) + 1, feed)))
        storeArticles(prepareArticles(initial))
    }

    @Transaction
    open fun initialize(
        prefs: SharedPreferences,
        repository: FeedRepository,
        skipBrokenCaches: Boolean = false,
    ): List<FeedSource> {
        if (!imported()) {
            val saved = prefs.getString("subscriptions", null)
            val feeds = if (saved != null) legacyFeeds(saved)
                else starterFeeds + legacyFeeds(prefs.getString("custom_feeds", null) ?: "[]")
            feeds.map { it.category }.distinct().forEach { insertFolder(it) }
            insertSubscriptions(feeds.mapIndexed { index, feed -> Subscription(index, feed) })
            for (feed in feeds) {
                val articles = try {
                    repository.legacyCache(feed)
                } catch (error: IOException) {
                    if (!skipBrokenCaches) throw error
                    continue
                }
                storeArticles(prepareArticles(articles))
            }
            markRead(prefs.getStringSet("read", emptySet()).orEmpty().map(::ReadArticle))
            finishImport(CompletedImport())
        }
        return subscriptions().map { it.feed }
    }
}

@Database(entities = [Subscription::class, Article::class, ReadArticle::class, CompletedImport::class, Folder::class, ArticleMark::class, SearchBody::class], version = 5)
@TypeConverters(PublicationDates::class)
internal abstract class ReaderDatabase : RoomDatabase() {
    abstract fun reader(): ReaderDao

    companion object {
        @Volatile private var instance: ReaderDatabase? = null

        fun get(context: Context): ReaderDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, ReaderDatabase::class.java, "reader.db")
                .addMigrations(folderMigration, opmlMigration, marksMigration, searchMigration)
                .build().also { instance = it }
        }
    }
}
