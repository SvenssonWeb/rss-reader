package dev.rssreader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedSelectionTest {
    private val first = FeedSource("z", "Z", "News", "https://example.org/z")
    private val second = FeedSource("a", "A", "Tech", "https://example.org/a")

    @Test
    fun firstLaunchAndLegacySelectionsUseDrawerOrder() {
        for (saved in listOf(null, "All articles", "folder:Tech", "missing")) {
            assertEquals(first, selectedSubscription(listOf(first, second), saved))
        }
    }

    @Test
    fun selectionSurvivesMoveAndFallsBackOnRemoval() {
        val moved = second.copy(category = first.category)
        assertEquals(moved, selectedSubscription(listOf(first, moved), second.id))
        assertEquals(first, selectedSubscription(listOf(first), second.id))
        assertNull(selectedSubscription(emptyList(), first.id))
    }
}
