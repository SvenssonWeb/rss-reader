package dev.rssreader.app

import org.junit.Assert.assertEquals
import org.junit.Test

class AppearanceTest {
    @Test
    fun existingInstallUsesOriginalAppearance() {
        assertEquals(Appearance(), Appearance.load(emptyMap<String, String>()))
    }

    @Test
    fun restoresChoicesIndependently() {
        val saved = mapOf("reader_size" to "LARGE", "reader_font" to "SERIF", "list_density" to "COMPACT")
        val expected = Appearance(ReadingSize.LARGE, ReadingFont.SERIF, ListDensity.COMPACT)
        assertEquals(expected, Appearance.load(saved))
        assertEquals(
            expected.copy(size = ReadingSize.NORMAL, density = ListDensity.STANDARD),
            Appearance.load(saved + mapOf("reader_size" to 12, "list_density" to "retired")),
        )
    }
}
