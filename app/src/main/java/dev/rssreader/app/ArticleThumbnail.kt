package dev.rssreader.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage

@Composable
internal fun ArticleThumbnail(
    url: String,
    refreshGeneration: Int,
    openArticle: () -> Unit,
    showPreview: () -> Unit,
    hidePreview: () -> Unit,
) {
    var failed by remember(url, refreshGeneration) { mutableStateOf(false) }
    val open by rememberUpdatedState(openArticle)
    val show by rememberUpdatedState(showPreview)
    val hide by rememberUpdatedState(hidePreview)

    if (!failed) {
        AsyncImage(
            model = url,
            contentDescription = "Article thumbnail",
            contentScale = ContentScale.Crop,
            modifier = Modifier.padding(vertical = 7.dp, horizontal = 8.dp)
                .size(85.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .semantics {
                    onClick(label = "Open article") { open(); true }
                }
                .pointerInput(url) {
                    detectTapGestures(
                        onPress = {
                            try {
                                tryAwaitRelease()
                            } finally {
                                hide()
                            }
                        },
                        onTap = { open() },
                        onLongPress = { show() },
                    )
                },
            onError = {
                failed = true
                hide()
            },
        )
    }
}

@Composable
internal fun ArticleImagePeek(url: String, onError: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.background(Color.Black.copy(alpha = 0.9f)), contentAlignment = Alignment.Center) {
        AsyncImage(
            model = url,
            contentDescription = "Image preview",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().padding(16.dp),
            onError = { onError() },
        )
    }
}
