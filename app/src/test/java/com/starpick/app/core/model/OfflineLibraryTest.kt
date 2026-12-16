package com.starpick.app.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineLibraryTest {
    @Test
    fun keepsAllStatusesTogetherAndDoesNotMergeSameTitleAcrossSites() {
        val tasks = listOf(
            task("s1", "v1", 0, 2, DownloadTask.Status.DONE, 9),
            task("s2", "v1", 0, 1, DownloadTask.Status.DONE, 7),
            task("s1", "v1", 1, 0, DownloadTask.Status.DOWNLOADING, 10),
            task("s1", "v1", 0, 0, DownloadTask.Status.QUEUED, 11),
            task("s1", "v1", 0, 1, DownloadTask.Status.FAILED, 12),
        )
        val groups = groupOfflineTitles(tasks)
        assertEquals(listOf("s1", "s2"), groups.map { it.sourceId })
        assertEquals(listOf(tasks[3], tasks[2], tasks[4], tasks[0]), groups.first().tasks)
        assertEquals(listOf(tasks[3], tasks[2]), groups.first().tasks.filter { it.isActiveDownload })
    }

    @Test
    fun retryProgressAndCompletionKeepTheSameGroupAndEpisodePositions() {
        val failed = task("s1", "v1", 1, 1, DownloadTask.Status.FAILED, 10)
        val otherFilm = task("s1", "v2", 0, 0, DownloadTask.Status.DONE, 10)
        val otherEpisode = task("s1", "v1", 0, 0, DownloadTask.Status.DONE, 8)
        val initial = groupOfflineTitles(listOf(otherFilm, failed, otherEpisode))
        for (status in DownloadTask.Status.entries) {
            val updated = failed.copy(status = status, done = 1, total = 3)
            val current = groupOfflineTitles(listOf(otherEpisode, updated, otherFilm))
            assertEquals(initial.map { it.key }, current.map { it.key })
            assertEquals(initial.map { it.tasks.map(DownloadTask::key) }, current.map { it.tasks.map(DownloadTask::key) })
            assertEquals(updated, current.single { it.vodId == "v1" }.tasks[1])
        }
    }

    @Test
    fun aSingleFailedDownloadDoesNotDisappearWhenQueued() {
        val failed = task("s1", "v1", 0, 0, DownloadTask.Status.FAILED, 8)
        val queued = failed.copy(status = DownloadTask.Status.QUEUED)
        val before = groupOfflineTitles(listOf(failed)).single()
        val after = groupOfflineTitles(listOf(queued)).single()
        assertEquals(before.key, after.key)
        assertEquals(before.tasks.single().key, after.tasks.single().key)
        assertEquals(DownloadTask.Status.QUEUED, after.tasks.single().status)
    }

    @Test
    fun groupKeysAreNotAmbiguousAndNewestTitleIsFirst() {
        val tasks = listOf(
            task("ab", "c", 0, 0, DownloadTask.Status.DONE, 1),
            task("a", "bc", 0, 0, DownloadTask.Status.DONE, 2),
        )
        val groups = groupOfflineTitles(tasks)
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
