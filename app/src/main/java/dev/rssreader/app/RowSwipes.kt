package dev.rssreader.app

import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal enum class SwipeAction(val label: String) {
    OFF("Disabled"), READ("Toggle read / unread"), KEEP("Keep unread"),
    STAR("Toggle star"), SAVE("Toggle saved")
}

internal data class RowSwipes(
    val left: SwipeAction = SwipeAction.OFF,
    val right: SwipeAction = SwipeAction.OFF,
) {
    fun direction(dx: Float) = if (dx < 0) left else right

    fun save(preferences: SharedPreferences) {
        preferences.edit().putString("row_left", left.name).putString("row_right", right.name).apply()
    }

    companion object {
        fun load(values: Map<String, *>) = RowSwipes(
            SwipeAction.entries.find { it.name == values["row_left"] } ?: SwipeAction.OFF,
            SwipeAction.entries.find { it.name == values["row_right"] } ?: SwipeAction.OFF,
        )
    }
}

@Composable
internal fun SwipeSettings(value: RowSwipes, change: (RowSwipes) -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Article list swipes") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Swipe across a row and release when the label changes color. Keep unread prevents automatic reading until you switch lists or mark the story read.")
                Choices("Swipe left", SwipeAction.entries, value.left, { it.label }) {
                    change(value.copy(left = it))
                }
                Choices("Swipe right", SwipeAction.entries, value.right, { it.label }) {
                    change(value.copy(right = it))
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
        dismissButton = { TextButton(onClick = { change(RowSwipes()) }) { Text("Reset") } },
    )
}

internal fun horizontalSwipe(dx: Float, dy: Float) = abs(dx) > abs(dy) * 1.5f

internal fun swipeReady(startDirection: Float, dx: Float, dy: Float, threshold: Float) =
    startDirection * dx > 0 && abs(dx) >= threshold && horizontalSwipe(dx, dy)

@Composable
internal fun SwipeRow(
    settings: RowSwipes,
    perform: (SwipeAction) -> Unit,
    open: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    val latestAction by rememberUpdatedState(perform)
    var hint by remember(settings) { mutableStateOf<Pair<SwipeAction, Boolean>?>(null) }
    val detector = if (settings == RowSwipes()) Modifier else Modifier.pointerInput(settings) {
        val edge = 24.dp.toPx()
        val threshold = 72.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.position.x < edge || down.position.x > size.width - edge) return@awaitEachGesture
            var direction = 0f
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    val delta = change.position - down.position
                    if (direction == 0f) {
                        if (!change.pressed) break
                        if (delta.getDistance() <= viewConfiguration.touchSlop) continue
                        if (!horizontalSwipe(delta.x, delta.y) || settings.direction(delta.x) == SwipeAction.OFF) break
                        direction = delta.x
                    }
                    change.consume()
                    val ready = swipeReady(direction, delta.x, delta.y, threshold)
                    val action = settings.direction(direction)
                    if (!change.pressed) {
                        if (ready) latestAction(action)
                        break
                    }
                    hint = action to ready
                }
            } finally {
                hint = null
            }
        }
    }
    Box(detector) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = open).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
        hint?.let { (action, ready) ->
            Surface(
                modifier = Modifier.align(Alignment.Center),
                shape = MaterialTheme.shapes.medium,
                color = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Text(if (ready) "Release · ${action.label}" else action.label,
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
    }
}
