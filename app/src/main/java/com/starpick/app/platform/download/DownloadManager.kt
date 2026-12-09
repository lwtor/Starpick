package com.starpick.app.platform.download

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import com.starpick.app.AppContainer
import com.starpick.app.core.model.DownloadTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.io.ByteArrayInputStream

/**
 * 离线下载调度：串行处理「排队中」的任务，逐个把一集的分片下进播放缓存。
 *
 * 关键约束：
 *  - 串行而不是并发：采集站 CDN 普遍限速/限连，并发只会让每集都变慢且更容易失败；
 *  - 复用播放器的缓存数据源（[AppContainer.prefetchSegment]），下载与播放共用同一份分片，
 *    不另起一套存储；分片按真实 URL 做 key，天然稳定、可离线命中；
 *  - HLS 列表本身几 KB，仍按小时桶缓存（避免源站换 CDN 后一直用旧地址），
 *    但列表 URL 会登记进 [AppContainer.offlineManifestUrls] 使用稳定 key，
 *    保证整集可离线打开。
 */
class DownloadManager(private val container: AppContainer) {

    private val _jobs = MutableStateFlow(emptyList<DownloadTask>())
    val jobs: StateFlow<List<DownloadTask>> = _jobs.asStateFlow()

    private val queueLock = Mutex()
    private val pending = ArrayDeque<String>()
    private var worker: Job? = null

    init {
        // 从持久化恢复：失败/完成态直接展示；排队态在重启后由用户手动重试。
        container.appScope.launch {
            container.store.downloads.collect { list -> _jobs.value = list }
        }
    }

    /** 加入队列，已在队列/已完成的同一集不重复添加。 */
    suspend fun enqueue(tasks: List<DownloadTask>) {
        if (tasks.isEmpty()) return
        val fresh = tasks.filter { task ->
            _jobs.value.none { it.key == task.key && it.status != DownloadTask.Status.FAILED }
        }
        if (fresh.isEmpty()) return
        val queued = fresh.map { it.copy(status = DownloadTask.Status.QUEUED) }
        container.store.saveDownloads(queued)
        // 先同步内存，别等 store 的 collect 回流——worker 可能已经来取任务了。
        val byKey = _jobs.value.associateBy { it.key }.toMutableMap()
        queued.forEach { byKey[it.key] = it }
        _jobs.value = byKey.values.sortedByDescending { it.createdAt }
        queueLock.withLock { fresh.forEach { pending.addLast(it.key) } }
        ensureWorker()
    }

    fun cancel(key: String) {
        container.appScope.launch {
            container.store.removeDownload(key)
            queueLock.withLock { pending.remove(key) }
            if (currentKey == key) currentJob?.cancel()
        }
    }

    fun retry(task: DownloadTask) {
        container.appScope.launch {
            container.store.saveDownload(task.copy(status = DownloadTask.Status.QUEUED, error = ""))
            queueLock.withLock { pending.addLast(task.key) }
            ensureWorker()
        }
    }

    fun clearFinished() {
        container.appScope.launch {
            _jobs.value.filter { it.isFinished }.forEach { container.store.removeDownload(it.key) }
        }
    }

    private var currentKey: String? = null
    private var currentJob: Job? = null

    private fun ensureWorker() {
        if (worker?.isActive == true) return
        worker = container.appScope.launch {
            while (isActive) {
                val key = queueLock.withLock { pending.removeFirstOrNull() }
                if (key == null) {
                    delay(200)
                    // 队列空且没在跑，退出省电；下次 enqueue 会重新拉起。
                    if (queueLock.withLock { pending.isEmpty() }) break
                    continue
                }
                val task = _jobs.value.firstOrNull { it.key == key } ?: continue
                if (task.status != DownloadTask.Status.QUEUED) continue
                currentKey = key
                currentJob = launch { runTask(task) }
                currentJob?.join()
                currentKey = null
                currentJob = null
            }
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun runTask(task: DownloadTask) {
        update(task.key) { it.copy(status = DownloadTask.Status.DOWNLOADING, error = "") }
        try {
            val urls = resolveSegmentUrls(task.url)
            if (urls.isEmpty()) throw IllegalStateException("解析不到播放分片")
            container.registerOfflineManifest(task.url)
            var done = 0
            update(task.key) { it.copy(total = urls.size, done = 0) }
            for (url in urls) {
                if (!container.appScope.isActive) throw CancellationException()
                // prefetchSegment 已做缓存命中判断，重复下载同一集不会二次写盘。
                container.prefetchSegment(url)
                done++
                update(task.key) { it.copy(done = done) }
            }
            update(task.key) { it.copy(status = DownloadTask.Status.DONE, done = urls.size) }
        } catch (e: CancellationException) {
            update(task.key) { it.copy(status = DownloadTask.Status.FAILED, error = "已取消") }
        } catch (t: Throwable) {
            update(task.key) {
                it.copy(status = DownloadTask.Status.FAILED, error = t.message?.take(80) ?: "下载失败")
            }
        }
    }

    private suspend fun update(key: String, transform: (DownloadTask) -> DownloadTask) {
        val current = _jobs.value.firstOrNull { it.key == key } ?: return
        val next = transform(current)
        _jobs.value = _jobs.value.map { if (it.key == key) next else it }
        container.store.saveDownload(next)
    }

    /**
     * 解析一集的分片地址。HLS 走官方解析器（支持 multivariant → media 两级），
     * 直链（mp4/ts 等）直接当成单片；解析失败时退回直链，让这类站也能用。
     */
    @OptIn(UnstableApi::class)
    private suspend fun resolveSegmentUrls(url: String): List<String> {
        if (!url.contains(".m3u8", ignoreCase = true)) return listOf(url)
        return try {
            val bytes = container.fetchBytes(url)
            val manifest: HlsPlaylist = HlsPlaylistParser().parse(
                Uri.parse(url),
                ByteArrayInputStream(bytes),
            )
            when (manifest) {
                is HlsMultivariantPlaylist -> {
                    val variant = manifest.variants.firstOrNull()?.url
                        ?: manifest.mediaPlaylistUrls.firstOrNull()
                        ?: return listOf(url)
                    val child = runCatching {
                        java.net.URI(manifest.baseUri).resolve(variant.toString()).toString()
                    }.getOrDefault(variant.toString())
                    parseMedia(child, container.fetchBytes(child))
                }
                is HlsMediaPlaylist -> parseMedia(url, bytes)
                else -> listOf(url)
            }
        } catch (t: Throwable) {
            // 列表拉取/解析失败：仍尝试把入口当直链下，至少 mp4 伪装的 m3u8 有机会成功。
            listOf(url)
        }
    }

    @OptIn(UnstableApi::class)
    private fun parseMedia(url: String, bytes: ByteArray): List<String> {
        val media = HlsPlaylistParser().parse(Uri.parse(url), ByteArrayInputStream(bytes)) as? HlsMediaPlaylist
            ?: return listOf(url)
        return media.segments.mapNotNull { segment ->
            segment.url?.takeIf { it.isNotBlank() }?.let { relative ->
                runCatching { java.net.URI(media.baseUri).resolve(relative).toString() }
                    .getOrDefault(relative)
            }
        }.ifEmpty { listOf(url) }
    }
}
