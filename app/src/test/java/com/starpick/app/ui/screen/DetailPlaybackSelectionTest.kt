package com.starpick.app.ui.screen

import com.starpick.app.core.model.VodItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DetailPlaybackSelectionTest {
    private val a = VodItem("A", "源 A", "1", "影片")
    private val b = VodItem("B", "源 B", "1", "影片")

    @Test
    fun switchingSourcesLeavesOnlyNewPlayingLineAndEpisodeSelected() {
        val candidates = listOf(a, b).flatMap { item -> (0..1).map { item.key to it } }
        val before = PlayTarget(a, groupIndex = 0, episodeIndex = 1)
        val after = PlayTarget(b, groupIndex = 1, episodeIndex = 1)

        assertEquals(listOf(a.key to 0), candidates.filter { before.isLine(it.first, it.second) })
        assertEquals(listOf(b.key to 1), candidates.filter { after.isLine(it.first, it.second) })
        assertEquals(1, after.episodeOn(b.key, 1, 2))
        assertNull(after.episodeOn(a.key, 0, 2))
        assertNull(after.episodeOn(a.key, 1, 2))
        assertNull(after.episodeOn(b.key, 0, 2))
    }

    @Test
    fun shorterFallbackLineHighlightsTheEpisodeThePlayerClampsTo() {
        val active = PlayTarget(a, groupIndex = 1, episodeIndex = 7)
        assertEquals(1, active.episodeOn(a.key, 1, 2))
        assertNull(active.episodeOn(a.key, 1, 0))
    }

    @Test
    fun twoItemsFromSameSiteAreStillDistinct() {
        val otherVersion = a.copy(vodId = "2")
        val active = PlayTarget(a, groupIndex = 1, episodeIndex = 0)
        assertFalse(active.isLine(otherVersion.key, 1))
    }
}
