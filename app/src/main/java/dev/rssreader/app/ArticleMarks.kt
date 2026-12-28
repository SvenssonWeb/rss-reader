package dev.rssreader.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val star = Path().apply {
    moveTo(12f, 2f)
    lineTo(15f, 9f)
    lineTo(22f, 9f)
    lineTo(16.5f, 14f)
    lineTo(18.5f, 21f)
    lineTo(12f, 17f)
    lineTo(5.5f, 21f)
    lineTo(7.5f, 14f)
    lineTo(2f, 9f)
    lineTo(9f, 9f)
    close()
}
private val bookmark = Path().apply {
    moveTo(5f, 3f)
    lineTo(19f, 3f)
    lineTo(19f, 21f)
    lineTo(12f, 16f)
    lineTo(5f, 21f)
    close()
}

@Composable
internal fun ArticleMarks(id: String, marks: Set<ArticleMark>, toggle: (String, CollectionKind) -> Unit) {
    Row {
        for (kind in CollectionKind.entries) {
            val checked = ArticleMark(id, kind) in marks
            val isStar = kind == CollectionKind.Starred
            val label = if (isStar) {
                if (checked) "Unstar article" else "Star article"
            } else if (checked) "Remove from Saved" else "Save article"
            val color = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            IconToggleButton(
                checked = checked,
                onCheckedChange = { toggle(id, kind) },
                modifier = Modifier.semantics { contentDescription = label },
            ) {
                Canvas(Modifier.size(22.dp)) {
                    scale(size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                        drawPath(if (isStar) star else bookmark, color, style = if (checked) Fill else Stroke(1.7f))
                    }
                }
            }
        }
    }
}
