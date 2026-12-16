package com.starpick.app.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineLibraryTest {
    @Test
    fun separatesFailedActiveAndCompletedAndDoesNotMergeSameTitleAcrossSites() {
        val tasks = listOf(
            task("s1", "v1", 0, 2, DownloadTask.Status.DONE, 9),
            task("s1", "v1", 1, 0, DownloadTask.Status.DONE, 8),
            task("s2", "v1", 0, 1, DownloadTask.Status.DONE, 7),
            task("s1", "v1", 0, 3, DownloadTask.Status.DOWNLOADING, 10),
            task("s1", "v1", 0, 4, DownloadTask.Status.QUEUED, 11),
            task("s1", "v2", 0, 0, DownloadTask.Status.FAILED, 12),
        )
        val completed = groupOfflineTitles(tasks, OfflineTab.COMPLETE)
        assertEquals(listOf("s1", "s2"), completed.map { it.sourceId })
        assertEquals(listOf(0, 2), completed.first().tasks.map { it.episodeIndex })
        assertEquals(listOf(3, 4), groupOfflineTitles(tasks, OfflineTab.ACTIVE).single().tasks.map { it.episodeIndex })
        assertEquals("v2", groupOfflineTitles(tasks, OfflineTab.FAILED).single().vodId)
    }

    @Test
    fun groupKeysAreNotAmbiguousAndNewestTitleIsFirst() {
        val tasks = listOf(
            task("ab", "c", 0, 0, DownloadTask.Status.DONE, 1),
            task("a", "bc", 0, 0, DownloadTask.Status.DONE, 2),
        )
        val groups = groupOfflineTitles(tasks, OfflineTab.COMPLETE)
        assertEquals(listOf("a", "ab"), groups.map { it.sourceId })
        assertEquals(2, groups.map { it.key }.distinct().size)
    }

    private fun task(source: String, vod: String, line: Int, episode: Int, status: DownloadTask.Status, time: Long) =
        DownloadTask(
            key = DownloadTask.keyOf(source, vod, line, episode),
            title = "同名标题", cover = "", sourceId = source, vodId = vod,
            lineIndex = line, episodeIndex = episode, episodeName = "", url = "",
            status = status, createdAt = time,
        )
}
