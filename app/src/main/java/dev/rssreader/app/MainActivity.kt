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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import org.jsoup.nodes.Entities
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val preferences = getSharedPreferences("reading", MODE_PRIVATE)
        val repository = FeedRepository(File(filesDir, "feeds"))
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF315E56))) {
                var read by remember {
                    mutableStateOf(preferences.getStringSet("read", emptySet()).orEmpty().toSet())
                }
                var readingFeeds by remember {
                    mutableStateOf(preferences.getStringSet("reading_mode_feeds", emptySet()).orEmpty().toSet())
                }
                var subscriptions by remember {
                    val saved = preferences.getString("subscriptions", null)
                    mutableStateOf(
                        if (saved != null) customFeedsFromJson(saved)
                        else starterFeeds + customFeedsFromJson(preferences.getString("custom_feeds", null)),
                    )
                }
                ReaderApp(
                    repository = repository,
                    subscriptions = subscriptions,
                    onSubscriptionsChanged = { updated ->
                        subscriptions = updated
                        preferences.edit().putString("subscriptions", updated.toSubscriptionJson()).apply()
                    },
                    read = read,
                    setRead = { updated ->
                        read = updated
                        preferences.edit().putStringSet("read", updated).apply()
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

private const val ALL = "All articles"
private fun folderSource(folder: String) = "folder:$folder"
private fun feedSource(id: String) = "feed:$id"

@Composable
private fun ReaderApp(
    repository: FeedRepository,
    subscriptions: List<FeedSource>,
    onSubscriptionsChanged: (List<FeedSource>) -> Unit,
    read: Set<String>,
    setRead: (Set<String>) -> Unit,
    readingFeeds: Set<String>,
    setReadingMode: (String, Boolean) -> Unit,
) {
    var feed by rememberSaveable { mutableStateOf(ALL) }
    var unreadOnly by rememberSaveable { mutableStateOf(true) }
    var session by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var sessionNumber by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var keepUnread by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var confirmMarkAll by rememberSaveable { mutableStateOf(false) }
    var expandedCategories by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var showAddFeed by rememberSaveable { mutableStateOf(false) }
    var addingFeed by remember { mutableStateOf(false) }
    var addFeedError by remember { mutableStateOf<String?>(null) }
    var managingFeedId by rememberSaveable { mutableStateOf<String?>(null) }
    var imagePreview by remember { mutableStateOf<Pair<String, String>?>(null) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var articlesByFeed by remember { mutableStateOf<Map<String, List<Article>>>(emptyMap()) }
    var errors by remember { mutableStateOf<Set<String>>(emptySet()) }
    var refreshRequest by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(true) }
    LaunchedEffect(repository, refreshRequest) {
        refreshing = true
        if (refreshRequest == 0) {
            val cached = subscriptions.associate { it.id to repository.cached(it) }
            articlesByFeed = cached + articlesByFeed
        }
        errors = emptySet()
        subscriptions.map { subscription ->
            async {
                try {
                    val updated = repository.refresh(subscription)
                    articlesByFeed = articlesByFeed + (subscription.id to updated)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    errors = errors + subscription.id
                }
            }
        }.awaitAll()
        refreshing = false
    }
    val categories = subscriptions.groupBy { it.category }
    val subscriptionsById = subscriptions.associateBy { it.id }
    val articles = articlesByFeed.filterKeys { it in subscriptionsById }.values.flatten().sortedByDescending { it.published }
    val source = articles.filter { matchesSource(it.feedId, feed, subscriptionsById) }
    val sourceName = when {
        feed.startsWith("folder:") -> feed.substringAfter(':')
        feed.startsWith("feed:") -> subscriptionsById[feed.substringAfter(':')]?.name ?: ALL
        else -> ALL
    }
    val visible = source.filter { !unreadOnly || it.id !in read }
    val pages = session.mapNotNull { id -> articles.firstOrNull { it.id == id } }
    val active = selected

    val context = LocalContext.current
    val preferences = context.getSharedPreferences("reading", Context.MODE_PRIVATE)
    var appearance by remember { mutableStateOf(Appearance.load(preferences.all)) }
    var showAppearance by rememberSaveable { mutableStateOf(false) }
    if (showAppearance) {
        AppearanceDialog(appearance, change = {
            appearance = it
            it.save(preferences)
        }, close = { showAppearance = false })
    }

    fun open(article: Article) {
        session = ArrayList(visible.map { it.id })
        sessionNumber++
        keepUnread = arrayListOf()
        selected = article.id
        setRead(read + article.id)
    }

    fun selectSource(name: String) {
        if (feed != name) {
            feed = name
            selected = null
            scope.launch { listState.scrollToItem(0) }
        }
        scope.launch { drawer.close() }
    }

    BackHandler(active != null && !drawer.isOpen) { selected = null }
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
                        TextButton(onClick = { unreadOnly = !unreadOnly }, shape = RectangleShape) {
                            Text(if (unreadOnly) "Unread" else "All")
                        }
                    }
                    HorizontalDivider()
                }
                ModalNavigationDrawer(
                    modifier = Modifier.weight(1f),
                    drawerState = drawer,
                    gesturesEnabled = active == null || drawer.isOpen,
                    drawerContent = {
                        ModalDrawerSheet(
                            drawerState = drawer,
                            drawerShape = RectangleShape,
                            windowInsets = WindowInsets(0, 0, 0, 0),
                        ) {
                            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                                fun unreadCount(source: String) =
                                    articles.count { matchesSource(it.feedId, source, subscriptionsById) && it.id !in read }

                                TextButton(onClick = {
                                    addFeedError = null
                                    showAddFeed = true
                                }, shape = RectangleShape) { Text("Add feed") }
                                TextButton(onClick = { showAppearance = true }, shape = RectangleShape) {
                                    Text("Appearance")
                                }
                                TextButton(onClick = {
                                    openBrowser(context, "https://svenssonweb.github.io/rss-reader/privacy.html")
                                }, shape = RectangleShape) {
                                    Text("Privacy policy")
                                }
                                FeedDrawerRow(
                                    name = ALL,
                                    unreadCount = unreadCount(ALL),
                                    selected = feed == ALL,
                                    onClick = { selectSource(ALL) },
                                )
                                categories.forEach { (category, feeds) ->
                                    val expanded = category in expandedCategories
                                    val folder = folderSource(category)
                                    FeedDrawerRow(
                                        name = category,
                                        unreadCount = unreadCount(folder),
                                        selected = feed == folder,
                                        onClick = { selectSource(folder) },
                                        expanded = expanded,
                                        onToggle = {
                                            expandedCategories = ArrayList(
                                                if (expanded) expandedCategories - category else expandedCategories + category,
                                            )
                                        },
                                    )
                                    if (expanded) {
                                        feeds.forEach { subscription ->
                                            val item = feedSource(subscription.id)
                                            FeedDrawerRow(
                                                name = subscription.name,
                                                unreadCount = unreadCount(item),
                                                selected = feed == item,
                                                nested = true,
                                                onClick = { selectSource(item) },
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
                                if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
                                val sourceErrors = errors.filter { matchesSource(it, feed, subscriptionsById) }
                                    .mapNotNull { subscriptionsById[it]?.name }
                                if (sourceErrors.isNotEmpty()) {
                                    Text(
                                        "Couldn’t refresh ${sourceErrors.joinToString()}",
                                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (visible.isEmpty() && !refreshing && sourceErrors.isEmpty()) {
                                    Text(if (unreadOnly) "No unread articles" else "No articles", Modifier.padding(20.dp))
                                }
                                LazyColumn(Modifier.weight(1f), state = listState) {
                                    items(visible, key = { it.id }) { article ->
                                        Row(
                                            Modifier.fillMaxWidth().clickable { open(article) }.padding(start = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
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
                                                setRead(if (article.id in read) read - article.id else read + article.id)
                                            }) { Text(if (article.id in read) "Unread" else "Read") }
                                        }
                                        HorizontalDivider()
                                    }
                                }
                                TextButton(
                                    enabled = source.any { it.id !in read },
                                    onClick = {
                                        if (feed == ALL) confirmMarkAll = true
                                        else setRead(read + source.map { it.id })
                                    },
                                ) { Text("Mark all read") }
                            }
                        }
                        if (wide) VerticalDivider()
                        if (active != null && pages.isNotEmpty()) {
                            key(sessionNumber) {
                                ArticleReader(
                                    appearance = appearance,
                                    onAppearance = { showAppearance = true },
                                    readingFeeds = readingFeeds,
                                    setReadingMode = setReadingMode,
                                    pages = pages,
                                    initialId = active,
                                    modifier = Modifier.weight(if (wide) 0.58f else 1f),
                                    onClose = { selected = null },
                                    onPage = { id ->
                                        selected = id
                                        if (id !in keepUnread && id !in read) setRead(read + id)
                                    },
                                    onKeepUnread = { id ->
                                        keepUnread = ArrayList(keepUnread + id)
                                        setRead(read - id)
                                    },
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
        val initialFolder = when {
            feed.startsWith("folder:") -> feed.substringAfter(':')
            feed.startsWith("feed:") -> subscriptionsById[feed.substringAfter(':')]?.category
            else -> null
        }
        AddFeedDialog(
            folders = categories.keys.toList(),
            initialFolder = initialFolder,
            adding = addingFeed,
            error = addFeedError,
            onDismiss = { showAddFeed = false },
            onAdd = { input, folder ->
                val url = normalizeFeedUrl(input)
                when {
                    url == null -> addFeedError = "Enter a valid RSS or Atom URL."
                    subscriptions.any { normalizeFeedUrl(it.url) == url } ->
                        addFeedError = "You’re already subscribed to this feed."
                    else -> {
                        addingFeed = true
                        addFeedError = null
                        scope.launch {
                            try {
                                val destination = categories.keys.firstOrNull { it.equals(folder, ignoreCase = true) } ?: folder
                                val (subscription, articles) = repository.subscribe(url, destination)
                                onSubscriptionsChanged(subscriptions + subscription)
                                articlesByFeed = articlesByFeed + (subscription.id to articles)
                                expandedCategories = ArrayList((expandedCategories + destination).distinct())
                                showAddFeed = false
                                selectSource(feedSource(subscription.id))
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                addFeedError = "Couldn’t load an RSS or Atom feed at this URL."
                            } finally {
                                addingFeed = false
                            }
                        }
                    }
                }
            },
        )
    }
    managingFeedId?.let(subscriptionsById::get)?.let { subscription ->
        FeedManagementDialog(
            subscription = subscription,
            folders = categories.keys.toList(),
            onDismiss = { managingFeedId = null },
            onMove = { destination ->
                val folder = categories.keys.firstOrNull { it.equals(destination, ignoreCase = true) } ?: destination
                onSubscriptionsChanged(subscriptions.map {
                    if (it.id == subscription.id) it.copy(category = folder) else it
                })
                expandedCategories = ArrayList((expandedCategories + folder).distinct())
                if (feed == folderSource(subscription.category) && categories[subscription.category]?.size == 1) {
                    selectSource(folderSource(folder))
                }
                managingFeedId = null
            },
            onUnsubscribe = {
                onSubscriptionsChanged(subscriptions.filterNot { it.id == subscription.id })
                articlesByFeed = articlesByFeed - subscription.id
                errors = errors - subscription.id
                if (feed == feedSource(subscription.id) ||
                    (feed == folderSource(subscription.category) && categories[subscription.category]?.size == 1)
                ) selectSource(ALL)
                managingFeedId = null
            },
        )
    }
    if (confirmMarkAll) {
        AlertDialog(
            onDismissRequest = { confirmMarkAll = false },
            title = { Text("Mark all articles read?") },
            confirmButton = {
                TextButton(onClick = {
                    setRead(read + articles.map { it.id })
                    confirmMarkAll = false
                }) { Text("Mark all read") }
            },
            dismissButton = {
                TextButton(onClick = { confirmMarkAll = false }) { Text("Cancel") }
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
    onToggle: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val background = when {
        selected && nested -> colors.primary.copy(alpha = 0.22f)
        selected -> colors.primary.copy(alpha = 0.14f)
        nested -> colors.onSurface.copy(alpha = 0.07f)
        else -> Color.Transparent
    }
    Row(Modifier.fillMaxWidth().background(background), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp)
                .combinedClickable(
                    onClick = onClick,
                    role = Role.Button,
                    onLongClick = onLongClick,
                    onLongClickLabel = if (onLongClick != null) "Manage $name" else null,
                )
                .padding(start = if (nested) 28.dp else 16.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, Modifier.weight(1f), fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            Text(unreadCount.toString(), style = MaterialTheme.typography.labelMedium)
        }
        if (onToggle != null && expanded != null) {
            val action = if (expanded) "Collapse" else "Expand"
            Box(
                Modifier.size(48.dp).clickable(onClickLabel = "$action $name", role = Role.Button, onClick = onToggle),
                contentAlignment = Alignment.Center,
            ) { Text(if (expanded) "▾" else "▸") }
        }
    }
    HorizontalDivider()
}

@Composable
private fun ArticleReader(
    appearance: Appearance,
    onAppearance: () -> Unit,
    readingFeeds: Set<String>,
    setReadingMode: (String, Boolean) -> Unit,
    pages: List<Article>,
    initialId: String,
    modifier: Modifier,
    onClose: () -> Unit,
    onPage: (String) -> Unit,
    onKeepUnread: (String) -> Unit,
    keepUnread: List<String>,
) {
    val pager = rememberPagerState(initialPage = pages.indexOfFirst { it.id == initialId }.coerceAtLeast(0)) {
        pages.size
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
            HorizontalPager(state = pager, modifier = Modifier.weight(1f), key = { pages[it].id }) { page ->
                val item = pages[page]
                val content = if (item.feedId in readingFeeds || simplified[item.id] == true) extracted[item.id] ?: item.html else item.html
                ArticleBody(item, content, appearance, Modifier.fillMaxSize())
            }
        }
        HorizontalDivider()
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(
                enabled = !showingWebPage && pager.currentPage > 0,
                onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage - 1).coerceAtLeast(0)) } },
            ) { Text("Previous") }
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

private fun matchesSource(feedId: String, source: String, subscriptions: Map<String, FeedSource>): Boolean =
    source == ALL || source == feedSource(feedId) ||
        subscriptions[feedId]?.let { source == folderSource(it.category) } == true

@Composable
private fun ArticleBody(article: Article, content: String, appearance: Appearance, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val markup = remember(content) { articleMarkup(content) }
    var selectedImage by remember(content) { mutableStateOf<ImageSelection?>(null) }
    var scrollOffset by remember(article, content) { mutableIntStateOf(0) }
    val html = remember(article, content, appearance.font) {
        val byline = listOfNotNull(article.feed, article.date.ifBlank { null }, article.author)
            .joinToString(" · ")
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
        ${markup.html.ifBlank { "<p>This feed did not include article text.</p>" }}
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
