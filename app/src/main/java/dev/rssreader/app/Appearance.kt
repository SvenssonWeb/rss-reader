package dev.rssreader.app

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal enum class ReadingSize(val label: String, val percent: Int) {
    SMALL("Small", 85), NORMAL("Normal", 100), LARGE("Large", 120), EXTRA("Extra large", 145)
}

internal enum class ReadingFont(val label: String, val css: String) {
    SANS("Sans serif", "sans-serif"), SERIF("Serif", "serif"), MONO("Monospace", "monospace")
}

internal enum class ListDensity(val label: String, val padding: Int, val lines: Int) {
    COMPACT("Compact", 4, 1), STANDARD("Standard", 8, 2), RELAXED("Relaxed", 14, 3)
}

internal data class Appearance(
    val size: ReadingSize = ReadingSize.NORMAL,
    val font: ReadingFont = ReadingFont.SANS,
    val density: ListDensity = ListDensity.STANDARD,
) {
    fun save(preferences: SharedPreferences) {
        preferences.edit().putString("reader_size", size.name)
            .putString("reader_font", font.name)
            .putString("list_density", density.name).apply()
    }

    companion object {
        fun load(values: Map<String, *>) = Appearance(
            ReadingSize.entries.find { it.name == values["reader_size"] } ?: ReadingSize.NORMAL,
            ReadingFont.entries.find { it.name == values["reader_font"] } ?: ReadingFont.SANS,
            ListDensity.entries.find { it.name == values["list_density"] } ?: ListDensity.STANDARD,
        )
    }
}

@Composable
internal fun AppearanceDialog(value: Appearance, change: (Appearance) -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Appearance") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Choices("Article text size", ReadingSize.entries, value.size, { it.label }) {
                    change(value.copy(size = it))
                }
                Choices("Article font", ReadingFont.entries, value.font, { it.label }) {
                    change(value.copy(font = it))
                }
                Choices("List density", ListDensity.entries, value.density, { it.label }) {
                    change(value.copy(density = it))
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
        dismissButton = { TextButton(onClick = { change(Appearance()) }) { Text("Reset") } },
    )
}

@Composable
internal fun <T> Choices(title: String, options: List<T>, selected: T, label: (T) -> String, choose: (T) -> Unit) {
    Text(title, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
    Column(Modifier.selectableGroup()) {
        options.forEach { option ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(option == selected, role = Role.RadioButton) { choose(option) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = option == selected, onClick = null)
                Text(label(option), Modifier.padding(start = 12.dp))
            }
        }
    }
}
