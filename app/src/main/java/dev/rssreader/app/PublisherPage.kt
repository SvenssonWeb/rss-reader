package dev.rssreader.app

import android.graphics.Bitmap
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONTokener

@Composable
internal fun PublisherPage(
    article: Article,
    modifier: Modifier,
    onReturn: () -> Unit,
    onExtracted: (String) -> Unit,
    onOpenExternal: (String) -> Unit,
) {
    val url = article.url ?: return
    val httpsUrl = if (url.startsWith("http://")) "https://" + url.removePrefix("http://") else url
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var extracting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val onExtractedLatest by rememberUpdatedState(onExtracted)
    val onExternalLatest by rememberUpdatedState(onOpenExternal)

    Column(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = onReturn) { Text("Return to reader") }
            TextButton(onClick = { onOpenExternal(url) }) { Text("Browser") }
            TextButton(
                enabled = !loading && !extracting && webView != null,
                onClick = {
                    val view = webView ?: return@TextButton
                    val pageUrl = view.url ?: return@TextButton
                    extracting = true
                    error = null
                    view.evaluateJavascript(CAPTURE_VISIBLE_PAGE) { encoded ->
                        scope.launch {
                            try {
                                val html = JSONTokener(encoded).nextValue() as? String
                                    ?: throw ReadingModeException("The page is too large to simplify.")
                                val cleaned = withContext(Dispatchers.IO) {
                                    extractReadingMode(html, pageUrl, article.title)
                                }
                                if (view.url == pageUrl) onExtractedLatest(cleaned)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: ReadingModeException) {
                                error = failure.message
                            } catch (_: Exception) {
                                error = "Couldn’t simplify this page."
                            } finally {
                                extracting = false
                            }
                        }
                    }
                },
            ) { Text("Simplify page") }
        }
        if (loading || extracting) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let {
            Text(it, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.error)
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                            loading = true
                            error = null
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            loading = false
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (!request.isForMainFrame) return false
                            if (request.url.scheme != "https") return true
                            if (request.hasGesture() && request.url.toString() != view.url) {
                                onExternalLatest(request.url.toString())
                                return true
                            }
                            return false
                        }
                    }
                    webView = this
                    loadUrl(httpsUrl)
                }
            },
            onRelease = { it.destroy() },
        )
    }
}

// Capture the normally displayed page only when the reader explicitly asks to simplify it.
private const val CAPTURE_VISIBLE_PAGE = """
    (() => {
        const clone = document.documentElement.cloneNode(true);
        const originals = document.documentElement.querySelectorAll('body *');
        const copies = clone.querySelectorAll('body *');
        for (let i = originals.length - 1; i >= 0; i--) {
            const style = getComputedStyle(originals[i]);
            if (style.display === 'none' || style.visibility === 'hidden') copies[i].remove();
            else if (originals[i] instanceof HTMLImageElement && originals[i].complete &&
                     originals[i].naturalWidth > 1 && originals[i].currentSrc) {
                copies[i].setAttribute('src', originals[i].currentSrc);
                for (const attr of ['data-src', 'data-original', 'data-lazy-src', 'data-srcset', 'srcset']) {
                    copies[i].removeAttribute(attr);
                }
            }
        }
        const html = clone.outerHTML;
        return html.length <= 5000000 ? html : null;
    })()
"""
