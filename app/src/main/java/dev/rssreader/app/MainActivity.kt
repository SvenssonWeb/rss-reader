package dev.rssreader.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import org.jsoup.nodes.Entities
import java.io.File

// Serialize short storage operations across activity recreation. Network I/O stays independent.
private val storage = Dispatchers.IO.limitedParallelism(1)
private val writes = CoroutineScope(SupervisorJob() + storage)

// Keep potentially long paging sessions across rotation without putting them in a Bundle.
internal class ReadingSession : ViewModel() {
    var discovered by mutableStateOf<List<FeedCandidate>>(emptyList())
    var opmlPreview by mutableStateOf<Pair<OpmlDocument, OpmlImport>?>(null)
    var ids by mutableStateOf<List<String>>(emptyList())
    var kept by mutableStateOf<Set<String>>(emptySet())
}

class MainActivity : ComponentActivity() {
    private val session by viewModels<ReadingSession>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val preferences = getSharedPreferences("reading", MODE_PRIVATE)
        val repository = FeedRepository(File(filesDir, "feeds"))
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF315E56))) {
                var readingFeeds by remember {
                    mutableStateOf(preferences.getStringSet("reading_mode_feeds", emptySet()).orEmpty().toSet())
                }
                var library by remember { mutableStateOf<Library?>(null) }
                var failed by remember { mutableStateOf(false) }
                var cacheFailure by remember { mutableStateOf(false) }
                var skipBrokenCaches by remember { mutableStateOf(false) }
                val dao = remember { ReaderDatabase.get(applicationContext).reader() }
                LaunchedEffect(failed) {
                    if (!failed) {
                        try {
                            library = withContext(storage) {
                                dao.initialize(preferences, repository, skipBrokenCaches)
                                dao.library()
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            cacheFailure = error is java.io.IOException
                            failed = true
                        }
                    }
                }
                val loaded = library
                if (loaded == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (failed) {
                            Column {
                                Text("Couldn’t open your library. Your original data is still on this device.")
                                TextButton(onClick = { failed = false }) { Text("Retry") }
                                if (cacheFailure) {
                                    TextButton(onClick = { skipBrokenCaches = true; failed = false }) {
                                        Text("Skip unreadable feed caches and refresh")
                                    }
                                }
                            }
                        } else CircularProgressIndicator()
                    }
                } else ReaderApp(
                    readingSession = session,
                    repository = repository,
                    dao = dao,
                    subscriptions = loaded.feeds,
                    folders = loaded.folders,
                    onSubscriptionsChanged = { edit ->
                        library = withContext(storage) {
                            dao.edit()
                            dao.library()
                        }
                    },
                    readingFeeds = readingFeeds,
                    setReadingMode = { feedId, enabled ->
                        readingFeeds = if (enabled) readingFeeds + feedId else readingFeeds - feedId
                        preferences.edit().putStringSet("reading_mode_feeds", readingFeeds).apply()
                    },
                )
            }
        }
    }
}

internal fun readerPages(session: List<String>, source: List<Article>, selected: String?): List<Article> {
    if (selected == null) return emptyList()
    val byId = source.associateBy { it.id }
    if (selected !in byId) return emptyList()
    return if (session.isEmpty()) listOfNotNull(byId[selected]) else session.mapNotNull(byId::get)
}

internal fun selectedSubscription(feeds: List<FeedSource>, id: String?) =
    feeds.firstOrNull { it.id == id } ?: feeds.firstOrNull()

internal fun restoredFolders(saved: Any?, folders: Set<String>): Set<String> =
    (saved as? Set<*>)?.filterIsInstance<String>()?.intersect(folders).orEmpty()

@Composable
private fun ReaderApp(
    readingSession: ReadingSession,
    repository: FeedRepository,
    subscriptions: List<FeedSource>,
    folders: List<String>,
    dao: ReaderDao,
    onSubscriptionsChanged: suspend (ReaderDao.() -> Unit) -> Unit,
    readingFeeds: Set<String>,
    setReadingMode: (String, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val preferences = context.getSharedPreferences("reading", Context.MODE_PRIVATE)
    var feedId by remember { mutableStateOf(preferences.all["selected_feed"] as? String) }
    val feed = selectedSubscription(subscriptions, feedId)
    LaunchedEffect(feed?.id) {
        feedId = feed?.id
        preferences.edit().putString("selected_feed", feed?.id).apply()
    }
    var unreadOnly by rememberSaveable { mutableStateOf(true) }
    var collection by rememberSaveable { mutableStateOf<CollectionKind?>(null) }
    val markRows by remember(dao) { dao.marks() }.collectAsState(emptyList())
    val marks = remember(markRows) { markRows.toSet() }
    val session = readingSession.ids
    var sessionNumber by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    DisposableEffect(selected) {
        selected?.let { OpenArticles.show(readingSession, it) }
        onDispose { OpenArticles.close(readingSession) }
    }
    val keepUnread = readingSession.kept
    var swipes by remember { mutableStateOf(RowSwipes.load(preferences.all)) }
    var showSwipes by rememberSaveable { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(Sorting.load(preferences.all)) }
    var showSorting by rememberSaveable { mutableStateOf(false) }
    val categories = remember(subscriptions, folders, sorting.feeds) {
        val grouped = subscriptions.groupBy { it.category }
        folders.associateWith { sorting.feeds.arrange(grouped[it].orEmpty()) }
    }
    var creatingFolder by rememberSaveable { mutableStateOf(false) }
    var managingFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var expandedCategories by remember {
        mutableStateOf(restoredFolders(preferences.all["expanded_folders"], categories.keys))
    }
    LaunchedEffect(categories.keys, expandedCategories) {
        val valid = expandedCategories.intersect(categories.keys)
        expandedCategories = valid
        preferences.edit().putStringSet("expanded_folders", valid).apply()
    }
    var showAddFeed by rememberSaveable { mutableStateOf(false) }
    var addingFeed by remember { mutableStateOf(false) }
    var addFeedError by remember { mutableStateOf<String?>(null) }
    var managingFeedId by rememberSaveable { mutableStateOf<String?>(null) }
    var imagePreview by remember { mutableStateOf<Pair<String, String>?>(null) }
    val drawer = rememberDrawerState(
        if (preferences.all["drawer_open"] == true) DrawerValue.Open else DrawerValue.Closed,
    )
    LaunchedEffect(drawer) {
        snapshotFlow { drawer.currentValue }.collect { value ->
            preferences.edit().putBoolean("drawer_open", value == DrawerValue.Open).apply()
        }
    }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val counts by remember(dao) { dao.unreadCounts() }.collectAsState(emptyList())
    val unreadByFeed = counts.associate { it.feedId to it.unread }
    val app = context.applicationContext
    fun saveReadState(action: ReaderDao.() -> Unit) {
        writes.launch {
            try {
                dao.action()
            } catch (_: android.database.SQLException) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, "Couldn’t save article status", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    var errors by remember { mutableStateOf<Set<String>>(emptySet()) }
    var refreshRequest by remember { mutableIntStateOf(0) }
    var options by remember { mutableStateOf(RefreshOptions.load(preferences)) }
    var showRefresh by rememberSaveable { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(options.onOpen) }
    LaunchedEffect(Unit) {
        if (!options.schedule(app)) Toast.makeText(app, "Check background refresh settings", Toast.LENGTH_LONG).show()
    }
    LaunchedEffect(repository, refreshRequest) {
        if (refreshRequest > 0 || options.onOpen) {
            refreshing = true
            errors = emptySet()
            try {
                errors = refreshFeeds(dao) { repository.refresh(it) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                errors = subscriptions.mapTo(mutableSetOf()) { it.id }
            } finally {
                refreshing = false
            }
        }
        try {
            withContext(storage) { dao.applyRetention(preferences) }
        } catch (_: android.database.SQLException) {
            Toast.makeText(app, "Couldn’t clean up the article cache", Toast.LENGTH_LONG).show()
        }
    }
    var appearance by remember { mutableStateOf(Appearance.load(preferences.all)) }
    var showAppearance by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    if (showSettings) {
        SettingsScreen(
            appearance = appearance,
            sorting = sorting,
            swipes = swipes,
            refresh = options,
            onAppearance = { showAppearance = true },
            onSort = { showSorting = true },
            onSwipes = { showSwipes = true },
            onRefresh = { showRefresh = true },
            onPrivacy = { openBrowser(context, "https://svenssonweb.github.io/rss-reader/privacy.html") },
            onBack = { showSettings = false },
        ) {
            CacheSettings(dao, preferences)
            HorizontalDivider()
            OpmlActions(dao, readingSession, onSubscriptionsChanged) { refreshRequest++ }
        }
    }
    if (showRefresh) {
        RefreshDialog(options, save = { next ->
            if (next.schedule(app)) {
                next.save(preferences)
                options = next
                true
            } else false
        }, close = { showRefresh = false })
    }
    val subscriptionsById = subscriptions.associateBy { it.id }
    fun toggle(id: String, kind: CollectionKind) {
        saveReadState { toggleMark(id, kind) }
    }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var everywhere by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf(ArticleFilter.All) }
    var retry by remember { mutableIntStateOf(0) }
    val allSources = searching && everywhere
    val term = if (searching) query.trim().searchKey() else ""
    val matches = searchBodies(dao, term, retry)
    val loadedHistory = key(feed?.id, collection, allSources) {
        val kind = collection
        if (allSources) remember(dao) { dao.history(null) }.collectAsState(null).value
        else if (kind != null) remember(dao, kind) { dao.collection(kind) }.collectAsState(null).value
        else {
            val id = feed?.id
            if (id == null) emptyList() else remember(dao, id) { dao.history(id) }.collectAsState(null).value
        }
    }
    val history = loadedHistory.orEmpty()
    val articles = remember(history) { history.map { it.article } }
    val source = remember(articles, sorting.articles) { sorting.articles.arrange(articles) }
    val read = remember(history) { history.filter { it.isRead }.mapTo(hashSetOf()) { it.article.id } }
    val sourceName = if (allSources) "All sources" else collection?.name ?: feed?.name ?: "No subscriptions"
    val visible = remember(source, searching, collection, unreadOnly, read, filter, marks, term, matches) {
        if (!searching) source.filter { collection != null || !unreadOnly || it.id !in read }
        else if (matches == null || matches.failed) emptyList()
        else source.filter { filter.matches(it.id, read, marks) && it.matchesSearch(term, matches.ids) }
    }
    fun closeSearch() {
        searching = false
        query = ""
        everywhere = false
        filter = ArticleFilter.All
        selected = null
    }
    LaunchedEffect(searching, term, filter, allSources, matches != null) {
        if (searching && matches != null) listState.scrollToItem(0)
    }
    val pages = remember(session, source, selected) { readerPages(session, source, selected) }
    // A collection can shrink while its reader is open, including after process death.
    val active = selected?.takeIf { id -> pages.any { it.id == id } }
    LaunchedEffect(loadedHistory != null, active, selected) {
        if (loadedHistory != null && active == null) selected = null
    }

    if (showSwipes) {
        SwipeSettings(swipes, change = {
            swipes = it
            it.save(preferences)
        }, close = { showSwipes = false })
    }
    if (showSorting) {
        SortingDialog(sorting, change = { next ->
            if (next.articles != sorting.articles) listState.requestScrollToItem(0)
            sorting = next
            next.save(preferences)
        }, close = { showSorting = false })
    }
    if (showAppearance) {
        AppearanceDialog(appearance, change = {
            appearance = it
            it.save(preferences)
        }, close = { showAppearance = false })
    }

    fun rowAction(id: String, action: SwipeAction) {
        when (action) {
            SwipeAction.OFF -> Unit
            SwipeAction.STAR -> toggle(id, CollectionKind.Starred)
            SwipeAction.SAVE -> toggle(id, CollectionKind.Saved)
            SwipeAction.KEEP -> {
                readingSession.kept = readingSession.kept + id
                saveReadState { markUnread(id) }
            }
            SwipeAction.READ -> {
                readingSession.kept = readingSession.kept - id
                saveReadState {
                    if (id in read) markUnread(id) else markRead(listOf(ReadArticle(id)))
                }
            }
        }
    }

    fun open(article: Article) {
        readingSession.ids = visible.map { it.id }
        sessionNumber++
        selected = article.id
        if (article.id !in keepUnread) saveReadState { markRead(listOf(ReadArticle(article.id))) }
    }

    fun selectFeed(id: String?, kind: CollectionKind? = null) {
        if (searching) closeSearch()
        if (feed?.id != id || collection != kind) {
            collection = kind
            feedId = id
            readingSession.ids = emptyList()
            readingSession.kept = emptySet()
            selected = null
            scope.launch { listState.scrollToItem(0) }
        }
        scope.launch { drawer.close() }
    }

    // At the list with the drawer open, let Android handle Back normally.
    BackHandler(active != null || !drawer.isOpen) {
        if (active != null) selected = null else if (searching) closeSearch() else scope.launch { drawer.open() }
    }
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val wide = maxWidth >= 720.dp
            Column(Modifier.fillMaxSize()) {
                if (wide || active == null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            scope.launch {
                                if (drawer.targetValue == DrawerValue.Open) drawer.close() else drawer.open()
                            }
                        }, shape = RectangleShape) { Text("Feeds") }
                        Text(sourceName, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        TextButton(onClick = { refreshRequest++ }, enabled = !refreshing, shape = RectangleShape) {
                            Text("Refresh")
                        }
                        if (!searching && collection == null) TextButton(onClick = { unreadOnly = !unreadOnly }, shape = RectangleShape) {
                            Text(if (unreadOnly) "Unread" else "All")
                        }
                        if (!searching) IconButton(onClick = { searching = true }) {
                            val tint = MaterialTheme.colorScheme.onSurface
                            androidx.compose.foundation.Canvas(Modifier.size(24.dp).semantics { contentDescription = "Search" }) {
                                val center = androidx.compose.ui.geometry.Offset(size.width * .42f, size.height * .42f)
                                drawCircle(tint, size.width * .28f, center, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                                drawLine(tint, center * 1.47f, center * 2.1f, 2.dp.toPx())
                            }
                        }
                    }
                    HorizontalDivider()
                }
                ModalNavigationDrawer(
                    modifier = Modifier.weight(1f),
                    drawerState = drawer,
                    gesturesEnabled = active == null || drawer.isOpen,
                    drawerContent = {
                        // The stateful sheet consumes Back to close the drawer.
                        ModalDrawerSheet(
                            drawerShape = RectangleShape,
                            windowInsets = WindowInsets(0, 0, 0, 0),
                        ) {
                            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                                CollectionKind.entries.forEach { kind ->
                                    FeedDrawerRow(
                                        name = kind.name,
                                        unreadCount = markRows.count { it.kind == kind },
                                        selected = collection == kind,
                                        onClick = { selectFeed(feed?.id, kind) },
                                    )
                                }
                                fun unreadCount(item: FeedSource) =
                                    unreadByFeed[item.id] ?: 0

                                FlowRow {
                                    TextButton(onClick = {
                                        addFeedError = null
                                        showAddFeed = true
                                    }, shape = RectangleShape) { Text("Add feed") }
                                    TextButton(onClick = { creatingFolder = true }, shape = RectangleShape) {
                                        Text("New folder")
                                    }
                                    TextButton(onClick = { showSettings = true }) { Text("Settings") }
                                }
                                categories.forEach { (category, feeds) ->
                                    val expanded = category in expandedCategories
                                    FeedDrawerRow(
                                        name = category,
                                        unreadCount = feeds.sumOf(::unreadCount),
                                        selected = false,
                                        expanded = expanded,
                                        onLongClick = { managingFolder = category },
                                        onClick = {
                                            expandedCategories = if (expanded) expandedCategories - category
                                            else expandedCategories + category
                                        },
                                    )
                                    if (expanded) {
                                        if (feeds.isEmpty()) {
                                            Text(
                                                "Empty folder",
                                                Modifier.padding(start = 28.dp, top = 8.dp, bottom = 8.dp),
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                        feeds.forEach { subscription ->
                                            FeedDrawerRow(
                                                name = subscription.name,
                                                unreadCount = unreadCount(subscription),
                                                selected = collection == null && feed?.id == subscription.id,
                                                nested = true,
                                                onClick = { selectFeed(subscription.id) },
                                                onLongClick = { managingFeedId = subscription.id },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                ) {
                    Row(Modifier.fillMaxSize()) {
                        if (wide || active == null) {
                            Column(Modifier.weight(if (wide) 0.42f else 1f).fillMaxHeight()) {
                                if (searching) SearchControls(
                                    query, { query = it }, everywhere, { selected = null; everywhere = it },
                                    filter, { filter = it }, ::closeSearch,
                                )
                                if (refreshing || matches == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                                val sourceErrors = listOfNotNull(feed?.takeIf { collection == null && it.id in errors }?.name)
                                if (!searching && sourceErrors.isNotEmpty()) {
                                    Text(
                                        "Couldn’t refresh ${sourceErrors.joinToString()}",
                                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (searching) {
                                    when {
                                        matches == null || loadedHistory == null -> Text("Searching…", Modifier.padding(12.dp))
                                        matches.failed -> TextButton(onClick = { retry++ }) { Text("Search failed. Retry") }
                                        visible.isEmpty() -> Text("No matching articles. Try another term, source or filter.", Modifier.padding(12.dp))
                                    }
                                } else if (collection != null && visible.isEmpty()) {
                                    Text("No ${collection?.name?.lowercase()} articles", Modifier.padding(20.dp))
                                } else if (collection == null && feed == null) {
                                    Text("No subscriptions", Modifier.padding(20.dp))
                                    TextButton(onClick = { addFeedError = null; showAddFeed = true }) { Text("Add feed") }
                                } else if (visible.isEmpty() && !refreshing && sourceErrors.isEmpty()) {
                                    Text(if (unreadOnly) "No unread articles" else "No articles", Modifier.padding(20.dp))
                                }
                                LazyColumn(Modifier.weight(1f), state = listState) {
                                    items(visible, key = { it.id }) { article ->
                                        SwipeRow(
                                            settings = swipes,
                                            perform = { rowAction(article.id, it) },
                                            open = { open(article) },
                                        ) {
                                            Column(Modifier.weight(1f).padding(vertical = appearance.density.padding.dp)) {
                                                Text(
                                                    "${article.feed}  ·  ${article.date}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                                Text(
                                                    article.title,
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    fontWeight = if (article.id in read) FontWeight.Normal else FontWeight.Bold,
                                                )
                                                if (article.snippet.isNotBlank()) {
                                                    Text(article.snippet, style = MaterialTheme.typography.bodySmall, maxLines = appearance.density.lines)
                                                }
                                                ArticleMarks(article.id, marks, ::toggle)
                                            }
                                            article.listImage?.let { image ->
                                                ArticleThumbnail(
                                                    url = image.thumbnailUrl,
                                                    refreshGeneration = refreshRequest,
                                                    openArticle = { open(article) },
                                                    showPreview = { imagePreview = article.id to image.previewUrl },
                                                    hidePreview = {
                                                        if (imagePreview?.first == article.id) imagePreview = null
                                                    },
                                                )
                                            }
                                            TextButton(onClick = {
                                                rowAction(article.id, SwipeAction.READ)
                                            }) { Text(if (article.id in read) "Unread" else "Read") }
                                        }
                                        HorizontalDivider()
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    TextButton(
                                        enabled = visible.any { it.id !in read },
                                        onClick = {
                                            readingSession.kept = readingSession.kept - visible.map { it.id }.toSet()
                                            saveReadState { markRead(visible.map { ReadArticle(it.id) }) }
                                        },
                                    ) { Text(if (searching) "Mark results read" else "Mark all read") }
                                    TextButton(onClick = { showSorting = true }) { Text("Sort") }
                                }
                            }
                        }
                        if (wide) VerticalDivider()
                        if (active != null && pages.isNotEmpty()) {
                            key(sessionNumber) {
                                ArticleReader(
                                    dao = dao,
                                    appearance = appearance,
                                    onAppearance = { showAppearance = true },
                                    readingFeeds = readingFeeds,
                                    setReadingMode = setReadingMode,
                                    marks = marks,
                                    toggle = ::toggle,
                                    pages = pages,
                                    initialId = active,
                                    modifier = Modifier.weight(if (wide) 0.58f else 1f),
                                    onClose = { selected = null },
                                    onPage = { id ->
                                        selected = id
                                        if (id !in keepUnread && id !in read) saveReadState { markRead(listOf(ReadArticle(id))) }
                                    },
                                    onKeepUnread = { id -> rowAction(id, SwipeAction.KEEP) },
                                    keepUnread = keepUnread,
                                )
                            }
                        } else if (wide) {
                            Box(Modifier.weight(0.58f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                Text("Select an article")
                            }
                        }
                    }
                }
            }
            BackHandler(imagePreview != null) { imagePreview = null }
            imagePreview?.let { preview ->
                ArticleImagePeek(
                    url = preview.second,
                    onError = { if (imagePreview == preview) imagePreview = null },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
    if (showAddFeed) {
        AddFeedDialog(
            folders = folders,
            initialFolder = feed?.category,
            adding = addingFeed,
            error = addFeedError,
            candidates = readingSession.discovered,
            subscribed = remember(subscriptions) { subscriptions.mapNotNull { normalizeFeedUrl(it.url) }.toSet() },
            onEdit = { readingSession.discovered = emptyList(); addFeedError = null },
            onDismiss = { readingSession.discovered = emptyList(); showAddFeed = false },
            onAdd = { input, folder, fromWebsite ->
                val url = subscriptionUrl(input)
                when {
                    url == null -> addFeedError = "Enter a valid website or feed URL."
                    subscriptions.any { normalizeFeedUrl(it.url) == url } ->
                        addFeedError = "You’re already subscribed to this feed."
                    else -> {
                        addingFeed = true
                        addFeedError = null
                        scope.launch {
                            try {
                                val destination = categories.keys.firstOrNull { it.equals(folder, ignoreCase = true) } ?: folder
                                when (val result = repository.lookup(url, destination)) {
                                    is FeedLookup.Website -> when {
                                        fromWebsite -> addFeedError = "This link did not return a feed. Choose another link."
                                        result.candidates.isEmpty() -> addFeedError = "No RSS or Atom feeds found. Try a direct feed URL."
                                        else -> readingSession.discovered = result.candidates
                                    }
                                    is FeedLookup.Direct -> {
                                        onSubscriptionsChanged { subscribe(result.feed, result.articles) }
                                        expandedCategories = expandedCategories + destination
                                        readingSession.discovered = emptyList()
                                        showAddFeed = false
                                        selectFeed(result.feed.id)
                                    }
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                addFeedError = "Couldn’t load this website or feed. Check the URL and try again."
                            } finally {
                                addingFeed = false
                            }
                        }
                    }
                }
            },
        )
    }
    var savingSubscription by remember { mutableStateOf(false) }
    fun manage(change: suspend () -> Unit) {
        if (savingSubscription) return
        savingSubscription = true
        scope.launch {
            try {
                change()
                managingFeedId = null
                managingFolder = null
                creatingFolder = false
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                Toast.makeText(app, "Couldn’t save subscription changes", Toast.LENGTH_LONG).show()
            } finally {
                savingSubscription = false
            }
        }
    }
    val original = managingFolder
    if (creatingFolder || original in folders) {
        FolderDialog(
            original = original,
            folders = folders,
            hasFeeds = !categories[original].isNullOrEmpty(),
            saving = savingSubscription,
            onDismiss = {
                if (!savingSubscription) {
                    creatingFolder = false
                    managingFolder = null
                }
            },
            onSave = { name ->
                manage {
                    var changes = emptyMap<String, String>()
                    onSubscriptionsChanged {
                        if (original == null) createFolder(name) else changes = renameFolder(original, name)
                    }
                    if (original == null) expandedCategories = expandedCategories + name
                    else expandedCategories = expandedCategories.mapTo(mutableSetOf()) { changes[it] ?: it }
                }
            },
            onDelete = { destination ->
                if (original != null) manage {
                    onSubscriptionsChanged { deleteFolder(original, destination) }
                    expandedCategories = expandedCategories - original
                    if (destination != null) expandedCategories = expandedCategories + destination
                }
            },
        )
    }
    managingFeedId?.let(subscriptionsById::get)?.let { subscription ->
        FeedManagementDialog(
            subscription = subscription,
            folders = folders,
            onDismiss = { if (!savingSubscription) managingFeedId = null },
            onRename = { name ->
                manage { onSubscriptionsChanged { renameFeed(subscription.id, name) } }
            },
            onMove = { destination ->
                val folder = categories.keys.firstOrNull { it.equals(destination, ignoreCase = true) } ?: destination
                manage {
                    onSubscriptionsChanged { move(subscription.id, folder) }
                    expandedCategories = expandedCategories + folder
                }
            },
            onUnsubscribe = {
                val remaining = subscriptions.filterNot { it.id == subscription.id }
                manage {
                    onSubscriptionsChanged { unsubscribe(subscription.id) }
                    errors = errors - subscription.id
                    if (collection == null && feed?.id == subscription.id) selectFeed(remaining.firstOrNull()?.id)
                }
            },
        )
    }
}

@Composable
private fun FeedDrawerRow(
    name: String,
    unreadCount: Int,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    nested: Boolean = false,
    expanded: Boolean? = null,
) {
    val colors = MaterialTheme.colorScheme
    val background = when {
        selected && nested -> colors.primary.copy(alpha = 0.22f)
        selected -> colors.primary.copy(alpha = 0.14f)
        nested -> colors.onSurface.copy(alpha = 0.07f)
        else -> Color.Transparent
    }
    Row(
        Modifier.fillMaxWidth().background(background).heightIn(min = 48.dp)
            .semantics {
                if (expanded != null) stateDescription = if (expanded) "Expanded" else "Collapsed"
            }
            .combinedClickable(
                onClick = onClick,
                role = Role.Button,
                onLongClick = onLongClick,
                onLongClickLabel = if (onLongClick != null) "Manage $name" else null,
            )
            .padding(start = if (nested) 28.dp else 16.dp, end = if (expanded == null) 16.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, Modifier.weight(1f), fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
        Text(unreadCount.toString(), style = MaterialTheme.typography.labelMedium)
        if (expanded != null) {
            Box(Modifier.size(48.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                Text(if (expanded) "▾" else "▸")
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun ArticleReader(
    dao: ReaderDao,
    appearance: Appearance,
    onAppearance: () -> Unit,
    readingFeeds: Set<String>,
    setReadingMode: (String, Boolean) -> Unit,
    marks: Set<ArticleMark>,
    toggle: (String, CollectionKind) -> Unit,
    pages: List<Article>,
    initialId: String,
    modifier: Modifier,
    onClose: () -> Unit,
    onPage: (String) -> Unit,
    onKeepUnread: (String) -> Unit,
    keepUnread: Set<String>,
) {
    // Re-anchor a shrinking collection without disposing the reader or its keyed article view.
    val pageIds = remember(pages) { pages.map { it.id } }
    val pager = key(pageIds) {
        rememberPagerState(initialPage = pageIds.indexOf(initialId).coerceAtLeast(0)) { pages.size }
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val article = pages[pager.settledPage]
    val pageChanged by rememberUpdatedState(onPage)
    var loading by remember { mutableStateOf(false) }
    var extractionError by remember { mutableStateOf<String?>(null) }
    var retryExtraction by remember { mutableIntStateOf(0) }
    var webArticleId by rememberSaveable { mutableStateOf<String?>(null) }
    val extracted = remember { mutableStateMapOf<String, String>() }
    val simplified = remember { mutableStateMapOf<String, Boolean>() }
    val feedReading = article.url != null && article.feedId in readingFeeds
    val reading = feedReading || simplified[article.id] == true
    val showingWebPage = webArticleId == article.id
    BackHandler(showingWebPage) { webArticleId = null }
    LaunchedEffect(article.id) { pageChanged(article.id) }
    LaunchedEffect(article.id, feedReading, retryExtraction, showingWebPage) {
        loading = false
        extractionError = null
        val url = article.url
        if (url != null && feedReading && !showingWebPage && article.id !in extracted) {
            loading = true
            try {
                extracted[article.id] = loadReadingMode(url, article.title)
            } catch (error: CancellationException) {
                throw error
            } catch (error: ReadingModeException) {
                extractionError = error.message
            } catch (_: Exception) {
                extractionError = "Couldn’t load the full article. Check your connection and try again."
            } finally {
                loading = false
            }
        }
    }

    Column(modifier.fillMaxHeight()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                if (showingWebPage) webArticleId = null else onClose()
            }) { Text("Back") }
            article.url?.let {
                TextButton(onClick = {
                    webArticleId = null
                    simplified.remove(article.id)
                    if (feedReading || !reading) setReadingMode(article.feedId, !reading)
                }) {
                    Text(if (reading) "Feed view" else "Reading mode")
                }
                TextButton(onClick = { webArticleId = article.id }, enabled = !showingWebPage) { Text("Original") }
            }
            Text(
                "${pager.settledPage + 1} of ${pages.size}",
                Modifier.weight(1f).padding(end = 16.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
            )
        }
        HorizontalDivider()
        if (showingWebPage) {
            key(article.id) {
                PublisherPage(
                    article = article,
                    modifier = Modifier.weight(1f),
                    onReturn = { webArticleId = null },
                    onExtracted = { content ->
                        extracted[article.id] = content
                        simplified[article.id] = true
                        extractionError = null
                        webArticleId = null
                    },
                    onOpenExternal = { url -> openBrowser(context, url) },
                )
            }
        } else {
            if (reading && loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (reading && extractionError != null) {
                Text(
                    "${extractionError} Showing feed content.",
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onClick = { retryExtraction++ }) { Text("Retry") }
                    TextButton(onClick = { webArticleId = article.id }) { Text("Open web page") }
                }
            }
            HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f),
                userScrollEnabled = false,
                key = { pages[it].id },
            ) { page ->
                val item = pages[page]
                val body by remember(dao, item.id) { dao.observeBody(item.id) }.collectAsState(null)
                val content = if (item.feedId in readingFeeds || simplified[item.id] == true) {
                    extracted[item.id] ?: body
                } else body
                if (content == null) CircularProgressIndicator()
                else ArticleBody(item, content, appearance, Modifier.fillMaxSize())
            }
        }
        HorizontalDivider()
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(
                enabled = !showingWebPage && pager.currentPage > 0,
                onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage - 1).coerceAtLeast(0)) } },
            ) { Text("Previous") }
            ArticleMarks(article.id, marks, toggle)
            TextButton(onClick = onAppearance) { Text("Aa", Modifier.semantics { contentDescription = "Appearance" }) }
            TextButton(
                enabled = article.id !in keepUnread,
                onClick = { onKeepUnread(article.id) },
            ) { Text(if (article.id in keepUnread) "Kept unread" else "Keep unread") }
            TextButton(
                enabled = !showingWebPage && pager.currentPage < pages.lastIndex,
                onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage + 1).coerceAtMost(pages.lastIndex)) } },
            ) { Text("Next") }
        }
    }
}

@Composable
private fun ArticleBody(article: Article, content: String, appearance: Appearance, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val markup = remember(content) { articleMarkup(content) }
    var selectedImage by remember(content) { mutableStateOf<ImageSelection?>(null) }
    var scrollOffset by remember(article.id, content) { mutableIntStateOf(0) }
    val html = remember(article, content, appearance.font) {
        val byline = listOfNotNull(article.feed, article.date.ifBlank { null }, article.author)
            .joinToString(" · ")
        val fallback = if (article.url != null) {
            "<p>${Entities.escape(article.snippet)}</p><p>No cached text. Tap Original to read on the website.</p>"
        } else "<p>This feed did not include article text.</p>"
        val discussion = article.discussionUrl?.let { url ->
            val escaped = Entities.escape(url).replace("\"", "&quot;")
            """<p class="byline"><a href="$escaped">Discussion</a></p>"""
        }.orEmpty()
        """
        <!doctype html><html lang="en"><head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src https:; style-src 'unsafe-inline'">
        <style>
          body { color: #242927; background: #fff; margin: 20px; font: 1.05rem/1.6 ${appearance.font.css}; overflow-wrap: anywhere; }
          h1 { font-size: 1.65rem; line-height: 1.2; margin: .4em 0 .65em; }
          .byline { color: #48534f; font-size: .85rem; }
          img { max-width: 100%; height: auto; }
          .caption-frame { display: inline-block; position: relative; max-width: 100%; vertical-align: middle; }
          .caption-frame img { display: block; }
          .caption-button { position: absolute; right: 0; bottom: 0; width: 48px; height: 48px;
                            display: grid; place-items: center; border-radius: 50%; }
          .caption-button svg { width: 19px; height: 19px; padding: 5px; background: rgba(15,24,22,.86);
                                border: 1px solid rgba(255,255,255,.9); border-radius: 50%; }
          .caption-button:focus-visible { outline: 3px solid #009688; outline-offset: -3px; }
          pre, table { display: block; overflow-x: auto; }
          a { color: #315e56; }
        </style></head><body>
        <div class="byline">${Entities.escape(byline)}</div>
        <h1>${Entities.escape(article.title)}</h1>
        $discussion
        ${markup.html.ifBlank { fallback }}
        </body></html>
        """.trimIndent()
    }

    key(html) {
        val zoom = (appearance.size.percent * androidx.compose.ui.platform.LocalConfiguration.current.fontScale).roundToInt()
        AndroidView(
            update = { view ->
                view.settings.textZoom = zoom
            },
            modifier = modifier,
            factory = {
                WebView(it).apply {
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.javaScriptEnabled = false
                    settings.textZoom = zoom
                    val restoreOffset = scrollOffset
                    setOnScrollChangeListener { _, _, y, _, _ -> scrollOffset = y }
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            if (restoreOffset <= 0) return
                            view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                                override fun onComplete(requestId: Long) {
                                    if (!view.isAttachedToWindow || view.scrollY != 0) return
                                    view.scrollTo(0, restoreOffset)
                                }
                            })
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (!request.isForMainFrame || !request.hasGesture()) return true
                            val link = request.url.toString()
                            val image = markup.captionFor(link)
                            if (image != null) selectedImage = ImageSelection(image, ImageDialog.Caption)
                            else openBrowser(context, link)
                            return true
                        }
                    }
                    setOnLongClickListener {
                        val hit = hitTestResult
                        if (hit.type !in setOf(WebView.HitTestResult.IMAGE_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)) {
                            return@setOnLongClickListener false
                        }
                        val url = hit.extra ?: return@setOnLongClickListener false
                        if (Uri.parse(url).scheme != "https") return@setOnLongClickListener false
                        val image = markup.images.lastOrNull { it.url == url } ?: ArticleImage(url, "")
                        selectedImage = ImageSelection(image, ImageDialog.Actions)
                        true
                    }
                    loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                }
            },
            onRelease = {
                it.setOnScrollChangeListener(null)
                it.destroy()
            },
        )
    }
    selectedImage?.let { ArticleImageActions(it) { selectedImage = null } }
}

private fun openBrowser(context: Context, url: String) {
    val uri = Uri.parse(url)
    if (uri.scheme !in listOf("https", "http")) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
    }
}
