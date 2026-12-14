package com.starpick.app.platform.download

import com.starpick.app.core.model.DownloadTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadAttemptTest {
    private val task = DownloadTask(
        key = "test:episode:0:0",
        title = "Test",
        cover = "",
        sourceId = "test",
        vodId = "episode",
        lineIndex = 0,
        episodeIndex = 0,
        episodeName = "1",
        url = "https://example.invalid/episode.m3u8",
        status = DownloadTask.Status.QUEUED,
    )
    private val segments = listOf("first.ts", "second.ts", "third.ts")

    @Test
    fun failedSegmentStopsProgressAndRetryCanComplete() = runBlocking {
        val requested = mutableListOf<String>()
        val first = attempt(task, segments) { url ->
            requested += url
            url != "second.ts"
        }

        assertEquals(listOf("first.ts", "second.ts"), requested)
        assertFalse(first.any { it.status == DownloadTask.Status.DONE })
        val failed = first.last()
        assertEquals(DownloadTask.Status.FAILED, failed.status)
        assertEquals(1, failed.done)
        assertEquals(3, failed.total)
        assertTrue(failed.error.contains("2/3"))

        requested.clear()
        val retry = attempt(failed.copy(status = DownloadTask.Status.QUEUED), segments) { url ->
            requested += url
            true
        }
        assertEquals(segments, requested)
        assertEquals(0, retry.first().done)
        assertEquals(listOf(0, 0, 1, 2, 3, 3), retry.map { it.done })
        assertEquals(DownloadTask.Status.DONE, retry.last().status)
        assertEquals("", retry.last().error)
    }

    @Test
    fun failedDirectLinkNeverCompletes() = runBlocking {
        val states = attempt(task.copy(url = "https://example.invalid/episode.mp4"), listOf("episode.mp4")) {
            false
        }
        assertFalse(states.any { it.status == DownloadTask.Status.DONE })
        assertEquals(DownloadTask.Status.FAILED, states.last().status)
        assertEquals(0, states.last().done)
        assertEquals(1, states.last().total)
    }

    @Test
    fun cancellationDoesNotPublishCompletionOrOrdinaryFailure() = runBlocking {
        val states = mutableListOf<DownloadTask>()
        var propagated = false
        try {
            runDownloadAttempt(task, { segments }, {}, { throw CancellationException("cancel") }) {
                states += it
            }
        } catch (_: CancellationException) {
            propagated = true
        }
        assertTrue(propagated)
        assertTrue(states.isNotEmpty())
        assertTrue(states.all { it.status == DownloadTask.Status.DOWNLOADING })
    }

    private suspend fun attempt(
        task: DownloadTask,
        urls: List<String>,
        prefetch: suspend (String) -> Boolean,
    ): List<DownloadTask> {
        val states = mutableListOf<DownloadTask>()
        runDownloadAttempt(task, { urls }, {}, prefetch) { states += it }
        return states
    }
}
