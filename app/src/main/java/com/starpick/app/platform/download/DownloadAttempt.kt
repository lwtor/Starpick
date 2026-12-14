package com.starpick.app.platform.download

import com.starpick.app.core.model.DownloadTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 单次下载：只在全部所需资源均预取成功后发布完成态。 */
internal suspend fun runDownloadAttempt(
    task: DownloadTask,
    resolveUrls: suspend (String) -> List<String>,
    registerManifest: (String) -> Unit,
    prefetch: suspend (String) -> Boolean,
    publish: suspend (DownloadTask) -> Unit,
) {
    var state = task.copy(status = DownloadTask.Status.DOWNLOADING, total = 0, done = 0, error = "")
    publish(state)
    try {
        val urls = resolveUrls(task.url)
        check(urls.isNotEmpty()) { "解析不到播放分片" }
        currentCoroutineContext().ensureActive()
        registerManifest(task.url)
        state = state.copy(total = urls.size)
        publish(state)
        for ((index, url) in urls.withIndex()) {
            currentCoroutineContext().ensureActive()
            val success = prefetch(url)
            currentCoroutineContext().ensureActive()
            check(success) { "第 ${index + 1}/${urls.size} 个下载资源失败，请重试" }
            state = state.copy(done = index + 1)
            publish(state)
        }
        currentCoroutineContext().ensureActive()
        publish(state.copy(status = DownloadTask.Status.DONE))
    } catch (e: CancellationException) {
        // 用户取消时由队列移除任务，不将协程取消写成普通下载失败。
        throw e
    } catch (e: Exception) {
        publish(state.copy(status = DownloadTask.Status.FAILED, error = e.message?.take(80) ?: "下载失败"))
    }
}
