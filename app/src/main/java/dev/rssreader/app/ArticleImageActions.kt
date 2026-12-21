package dev.rssreader.app

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.jsoup.nodes.Entities

internal data class ArticleImage(val url: String, val caption: String)

internal data class ImageSelection(val image: ArticleImage, val initial: ImageDialog)

internal enum class ImageDialog { Actions, Caption, Preview }

@Composable
internal fun ArticleImageActions(selection: ImageSelection, dismiss: () -> Unit) {
    val context = LocalContext.current
    val image = selection.image
    var dialog by remember(selection) { mutableStateOf(selection.initial) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (dialog == ImageDialog.Caption) "Image caption" else "Image") },
        text = {
            when (dialog) {
                ImageDialog.Actions -> Column {
                    if (image.caption.isNotBlank()) {
                        ImageActionRow("View caption") { dialog = ImageDialog.Caption }
                    }
                    ImageActionRow("View image") { dialog = ImageDialog.Preview }
                    ImageActionRow("Save image") {
                        saveImage(context, image.url)
                        dismiss()
                    }
                    ImageActionRow("Copy image URL") {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Image URL", image.url))
                        if (Build.VERSION.SDK_INT <= 32) {
                            Toast.makeText(context, "Image URL copied", Toast.LENGTH_SHORT).show()
                        }
                        dismiss()
                    }
                }
                ImageDialog.Caption -> Text(image.caption, Modifier.verticalScroll(rememberScrollState()))
                ImageDialog.Preview -> AndroidView(
                    modifier = Modifier.fillMaxWidth().height(320.dp),
                    factory = {
                        WebView(it).apply {
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            val escapedUrl = Entities.escape(image.url).replace("\"", "&quot;")
                            loadDataWithBaseURL(
                                null,
                                """
                                <meta name="viewport" content="width=device-width, initial-scale=1">
                                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src https:; style-src 'unsafe-inline'">
                                <style>body{margin:0}img{width:100%;height:auto}</style>
                                <img src="$escapedUrl" alt="">
                                """.trimIndent(),
                                "text/html", "UTF-8", null,
                            )
                        }
                    },
                    onRelease = { it.destroy() },
                )
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
    )
}

@Composable
private fun ImageActionRow(label: String, onClick: () -> Unit) {
    Text(label, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp))
}

private fun saveImage(context: Context, url: String) {
    val prefix = System.currentTimeMillis()
    val filename = "$prefix-${URLUtil.guessFileName(url, null, null)}"
    val request = DownloadManager.Request(Uri.parse(url))
        .setTitle(filename)
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
    if (Build.VERSION.SDK_INT >= 29) {
        request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
    } else {
        request.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, filename)
    }
    val message = try {
        context.getSystemService(DownloadManager::class.java).enqueue(request)
        "Image download started"
    } catch (_: RuntimeException) {
        "Couldn’t save image"
    }
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
