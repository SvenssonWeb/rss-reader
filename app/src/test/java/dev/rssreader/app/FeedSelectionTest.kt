package dev.rssreader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedSelectionTest {
    @Test
    fun restoreOnlyExistingExpandedFolders() {
        val folders = setOf("Tech", "News", "Comics")
        assertEquals(emptySet<String>(), restoredFolders(null, folders))
        assertEquals(emptySet<String>(), restoredFolders("News", folders))
        assertEquals(setOf("Tech", "Comics"), restoredFolders(setOf("Tech", "Old", "Comics", 1), folders))
        assertEquals(setOf("Comics"), restoredFolders(setOf("Comics"), folders))
    }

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
