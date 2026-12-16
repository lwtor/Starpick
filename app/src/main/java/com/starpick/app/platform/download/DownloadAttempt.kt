package com.starpick.app.platform.download

import com.starpick.app.core.model.DownloadTask
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private const val RESOURCE_CONCURRENCY = 3
private const val PROGRESS_INTERVAL_MS = 750L

/** Only publish completion when every distinct resource has been fetched successfully. */
internal suspend fun runDownloadAttempt(
    task: DownloadTask,
    resolveUrls: suspend (String) -> List<String>,
    registerManifest: (String) -> Unit,
    prefetch: suspend (String) -> Boolean,
    parallelism: Int = RESOURCE_CONCURRENCY,
    progressIntervalMs: Long = PROGRESS_INTERVAL_MS,
    monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    publish: suspend (DownloadTask) -> Unit,
) {
    var state = task.copy(status = DownloadTask.Status.DOWNLOADING, total = 0, done = 0, error = "")
    publish(state)
    try {
        // The downloader reads the complete resource URL, so repeated URLs need only one fetch.
        val urls = resolveUrls(task.url).distinct()
        check(urls.isNotEmpty()) { "解析不到播放分片" }
        currentCoroutineContext().ensureActive()
        registerManifest(task.url)
        state = state.copy(total = urls.size)
        publish(state)

        var lastProgressAt = monotonicMillis()
        coroutineScope {
            val next = AtomicInteger(0)
            val results = Channel<Pair<Int, Result<Boolean>>>(Channel.RENDEZVOUS)
            repeat(parallelism.coerceIn(1, minOf(RESOURCE_CONCURRENCY, urls.size))) {
                launch {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val index = next.getAndIncrement()
                        if (index >= urls.size) break
                        val result = try {
                            Result.success(prefetch(urls[index]))
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                        currentCoroutineContext().ensureActive()
                        results.send(index to result)
                        if (result.getOrNull() != true) break
                    }
                }
            }
            repeat(urls.size) {
                val (index, result) = results.receive()
                check(result.getOrThrow()) { "第 ${index + 1}/${urls.size} 个下载资源失败，请重试" }
                state = state.copy(done = state.done + 1)
                val now = monotonicMillis()
                if (now - lastProgressAt >= progressIntervalMs) {
                    // Saving every segment rewrites the whole task database. Terminal updates are always saved.
                    publish(state)
                    lastProgressAt = now
                }
            }
        }
        currentCoroutineContext().ensureActive()
        publish(state.copy(status = DownloadTask.Status.DONE))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        publish(state.copy(status = DownloadTask.Status.FAILED, error = e.message?.take(80) ?: "下载失败"))
    }
}
