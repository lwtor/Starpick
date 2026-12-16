package com.starpick.app.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EpisodeDownloadSelectionTest {
    private val source = VodItem("site-b", "源 B", "42", "剧名", cover = "https://example.com/cover.jpg")

    @Test
    fun `chooses HTTP media paths but not sharing pages or file URIs`() {
        val line = PlayGroup("线路 2", listOf(
            Episode("第 1 集", "https://example.com/share/123?file=movie.mp4"),
            Episode("第 2 集", "https://cdn.example.com/clip.M3U8?auth=1"),
            Episode("第 3 集", "http://example.com/video.mp4"),
            Episode("第 4 集", "file:///tmp/video.mp4"),
            Episode("第 5 集", "missing-host.mp4"),
        ))
        val selection = requireNotNull(EpisodeDownloadSelection.create(source, 1, line))

        assertEquals(setOf(1, 2), selection.downloadableIndexes)
        val tasks = selection.tasksFor(listOf(2, 1, 2, 0, 3, 5), now = 12)
        assertEquals(listOf("site-b:42:1:1", "site-b:42:1:2"), tasks.map { it.key })
        assertEquals(listOf("第 2 集", "第 3 集"), tasks.map { it.episodeName })
        assertEquals(line.episodes[1].url, tasks.first().url)
        assertEquals(DownloadTask.Status.QUEUED, tasks.first().status)
        assertEquals(12L, tasks.first().createdAt)
    }

    @Test
    fun `refresh after selection starts does not replace its source line or media`() {
        val original = Episode("正片", "https://example.com/watched.mp4")
        val media = mutableListOf(original)
        val selection = requireNotNull(EpisodeDownloadSelection.create(source, 1, PlayGroup("本线路", media)))
        media[0] = Episode("其他视频", "https://other.example.com/other.mp4")

        val task = selection.tasksFor(listOf(0), 12).single()
        assertEquals("site-b", task.sourceId)
        assertEquals(1, task.lineIndex)
        assertEquals(original.url, task.url)
        assertEquals("本线路", selection.lineName)
    }

    @Test
    fun `batch selection excludes existing and unsupported tasks but can retry failures`() {
        val line = PlayGroup("线路", List(5) { Episode("第 ${it + 1} 集", "https://example.com/$it.mp4") } +
            Episode("分享页", "https://example.com/share"))
        val selection = requireNotNull(EpisodeDownloadSelection.create(source, 1, line))
        val states = mapOf(
            selection.taskKey(0) to DownloadTask.Status.QUEUED,
            selection.taskKey(1) to DownloadTask.Status.DOWNLOADING,
            selection.taskKey(2) to DownloadTask.Status.DONE,
            selection.taskKey(3) to DownloadTask.Status.FAILED,
            DownloadTask.keyOf(source.sourceId, source.vodId, 0, 4) to DownloadTask.Status.DONE,
        )
        assertEquals(setOf(3, 4), selection.selectableIndexes(states::get))
    }

    @Test
    fun `fallback placeholder cannot queue downloads and sharing only line has no options`() {
        val line = PlayGroup("分享", listOf(Episode("正片", "https://example.com/share/episode")))
        assertNull(EpisodeDownloadSelection.create(source.copy(sourceId = ""), 0, line))
        assertNull(EpisodeDownloadSelection.create(source, 0, line.copy(episodes = emptyList())))
        val selection = EpisodeDownloadSelection.create(source, 0, line)
        assertNotNull(selection)
        assertFalse(requireNotNull(selection).hasDownloadableEpisodes)
        assertEquals(emptyList<DownloadTask>(), selection.tasksFor(listOf(0), 12))
    }
}
