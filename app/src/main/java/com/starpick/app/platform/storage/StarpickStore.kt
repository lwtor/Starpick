package com.starpick.app.platform.storage

import android.content.Context
import android.util.AtomicFile
import com.starpick.app.core.api.MAX_SOURCE_IMPORT_LENGTH
import com.starpick.app.core.api.SourceImportPlan
import com.starpick.app.core.api.planSourceImport
import com.starpick.app.core.model.DownloadTask
import com.starpick.app.core.model.SourceSite
import com.starpick.app.core.model.VodItem
import com.starpick.app.core.model.historyKeyOf
import com.starpick.app.core.model.WatchProgress
import com.starpick.app.core.repository.LibraryRepository
import com.starpick.app.core.repository.SourceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID

/**
 * 基础形态的本地存储：一个 JSON 文件 + 内存 StateFlow。
 * 没有引入 Room / KSP，也不写 @Serializable，纯粹是为了让工程现在就能编译跑起来；
 * 数据量变大后换成 SQLDelight 只需替换本文件，core 层契约不动。
 */
class StarpickStore(context: Context) : SourceRepository, LibraryRepository {

    private val file = File(context.applicationContext.filesDir, "starpick.json")
    private val mutex = Mutex()
    private val state = MutableStateFlow(load())

    /**
     * 对外暴露 StateFlow 而不是 Flow.map：
     *
     * 普通 Flow + `collectAsState(initial = emptyList())` 的首帧一定取 initial，第二帧才拿到真实值，
     * 于是每个页面都会先渲染一次「没有可用的采集源 / 片匣是空的」再跳成正常内容。
     * StateFlow 可以让 Compose 用它的 value 当首帧，从根上消掉这次闪烁。
     */
    private val _sources = MutableStateFlow(state.value.sources)
    private val _favorites = MutableStateFlow(state.value.favorites)
    private val _progress = MutableStateFlow(state.value.progress.sortedByDescending { it.updatedAt })
    private val _recent = MutableStateFlow(state.value.recent)
    private val _searchHistory = MutableStateFlow(state.value.searchHistory)
    private val _downloads = MutableStateFlow(state.value.downloads.sortedByDescending { it.createdAt })

    override val sources: StateFlow<List<SourceSite>> = _sources.asStateFlow()
    override val favorites: StateFlow<List<VodItem>> = _favorites.asStateFlow()
    override val progress: StateFlow<List<WatchProgress>> = _progress.asStateFlow()
    val recent: StateFlow<List<VodItem>> = _recent.asStateFlow()
    val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()
    val downloads: StateFlow<List<DownloadTask>> = _downloads.asStateFlow()

    override suspend fun add(name: String, baseUrl: String) {
        val site = SourceSite(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            baseUrl = baseUrl.trim().trimEnd('/'),
        )
        mutate { it.copy(sources = it.sources + site) }
    }

    /** Recheck duplicates under the same lock used by other source edits. */
    internal suspend fun importSources(text: String): SourceImportPlan {
        require(text.length <= MAX_SOURCE_IMPORT_LENGTH)
        return mutex.withLock {
            val current = state.value
            val plan = planSourceImport(text, current.sources.map { it.baseUrl })
            if (plan.entries.isNotEmpty()) {
                val next = current.copy(sources = current.sources + plan.entries.map {
                    SourceSite(id = UUID.randomUUID().toString(), name = it.name, baseUrl = it.baseUrl)
                })
                // Once writing begins, publish exactly the state that reached disk.
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) {
                        val atomic = AtomicFile(file)
                        val stream = atomic.startWrite()
                        try {
                            stream.write(next.toJson().toString().toByteArray(Charsets.UTF_8))
                            atomic.finishWrite(stream)
                        } catch (failure: Exception) {
                            atomic.failWrite(stream)
                            throw failure
                        }
                    }
                    state.value = next
                    publish(next)
                }
            }
            plan
        }
    }

    override suspend fun remove(id: String) = mutate { snapshot ->
        snapshot.copy(sources = snapshot.sources.filterNot { it.id == id })
    }

    override suspend fun setEnabled(id: String, enabled: Boolean) = mutate { snapshot ->
        snapshot.copy(
            sources = snapshot.sources.map { if (it.id == id) it.copy(enabled = enabled) else it },
        )
    }

    override suspend fun isFavorite(key: String): Boolean =
        state.value.favorites.any { it.key == key }

    override suspend fun toggleFavorite(item: VodItem) = mutate { snapshot ->
        val exists = snapshot.favorites.any { it.key == item.key }
        snapshot.copy(
            favorites = if (exists) {
                snapshot.favorites.filterNot { it.key == item.key }
            } else {
                snapshot.favorites + item
            },
        )
    }

    /** 打开详情时缓存一份完整条目，供「继续观看」重新进入播放页。同一部剧的不同源只留最新一份。 */
    suspend fun rememberItem(item: VodItem) = mutate { snapshot ->
        snapshot.copy(
            recent = (
                listOf(item) + snapshot.recent.filterNot { it.historyKey == item.historyKey }
                ).take(RECENT_LIMIT),
        )
    }

    fun itemFor(key: String): VodItem? =
        state.value.recent.firstOrNull { it.historyKey == key }

    override suspend fun progressFor(key: String): WatchProgress? =
        state.value.progress.firstOrNull { it.key == key }

    override suspend fun saveProgress(record: WatchProgress) = mutate { snapshot ->
        // 键在写入侧再算一次：即使调用方拿了旧键（源:片 id、只去空白的片名），
        // 同一部剧也只会有一行，不靠列表层二次合并。
        val normalized = if (record.key == historyKeyOf(record.title)) {
            record
        } else {
            record.copy(key = historyKeyOf(record.title))
        }
        val previous = snapshot.progress.firstOrNull { it.key == normalized.key }
        val merged = normalized.withPreviousDoubanAnchor(previous)
        snapshot.copy(
            // 最新在前：UI 的「继续观看」直接取前面几条，不排序会拿到最旧的记录。
            progress = (snapshot.progress.filterNot { it.key == merged.key } + merged)
                .sortedByDescending { it.updatedAt },
        )
    }

    override suspend fun clearProgress(key: String) = clearProgress(setOf(key))

    /** 批量删除观看记录：一次改内存 + 一次落盘，编辑模式下多选删除走这里。 */
    suspend fun clearProgress(keys: Collection<String>) = mutate { snapshot ->
        snapshot.copy(progress = snapshot.progress.filterNot { it.key in keys })
    }

    /** 搜索历史：最近搜过的排前面，重复关键词去重后提升到首位。 */
    suspend fun addSearchHistory(keyword: String) {
        val key = keyword.trim()
        if (key.isEmpty()) return
        mutate { snapshot ->
            snapshot.copy(
                searchHistory = (
                    listOf(key) + snapshot.searchHistory.filterNot { it.equals(key, ignoreCase = true) }
                    ).take(SEARCH_HISTORY_LIMIT),
            )
        }
    }

    suspend fun clearSearchHistory() = mutate { it.copy(searchHistory = emptyList()) }

    // ── 离线下载任务 ───────────────────────────────────────────────
    // 只记「下过哪些集 + 进度」，真正的字节在 SimpleCache 里；删任务不删缓存，
    // 由 DownloadManager 决定是否连带清理那几集的分片。

    /** 同一集（key 相同）只保留一条，重复入队视为更新。 */
    suspend fun saveDownload(task: DownloadTask) = mutate { snapshot ->
        snapshot.copy(
            downloads = (snapshot.downloads.filterNot { it.key == task.key } + task)
                .sortedByDescending { it.createdAt },
        )
    }

    suspend fun saveDownloads(tasks: Collection<DownloadTask>) = mutate { snapshot ->
        val byKey = snapshot.downloads.associateBy { it.key }.toMutableMap()
        tasks.forEach { byKey[it.key] = it }
        snapshot.copy(downloads = byKey.values.sortedByDescending { it.createdAt })
    }

    suspend fun removeDownload(key: String) = mutate { snapshot ->
        snapshot.copy(downloads = snapshot.downloads.filterNot { it.key == key })
    }

    suspend fun clearCompletedDownloadRecords() = mutate { snapshot ->
        snapshot.copy(downloads = snapshot.downloads.filterNot { it.status == DownloadTask.Status.DONE })
    }

    suspend fun clearDownloads() = mutate { it.copy(downloads = emptyList()) }

    private suspend fun mutate(transform: (State) -> State) {
        mutex.withLock {
            val next = transform(state.value)
            state.value = next
            publish(next)
            withContext(Dispatchers.IO) {
                file.writeText(next.toJson().toString())
            }
        }
    }

    /** 内存状态变更后同步刷新对外的 StateFlow，保证 UI 立刻拿到新值。 */
    private fun publish(snapshot: State) {
        _sources.value = snapshot.sources
        _favorites.value = snapshot.favorites
        _progress.value = snapshot.progress.sortedByDescending { it.updatedAt }
        _recent.value = snapshot.recent
        _searchHistory.value = snapshot.searchHistory
        _downloads.value = snapshot.downloads.sortedByDescending { it.createdAt }
    }

    private fun load(): State = runCatching {
        val text = AtomicFile(file).readFully().toString(Charsets.UTF_8)
        if (text.isBlank()) State() else Json.parseToJsonElement(text).jsonObject.toState()
    }.getOrDefault(State())

    private data class State(
        val sources: List<SourceSite> = emptyList(),
        val favorites: List<VodItem> = emptyList(),
        val progress: List<WatchProgress> = emptyList(),
        val recent: List<VodItem> = emptyList(),
        val searchHistory: List<String> = emptyList(),
        val downloads: List<DownloadTask> = emptyList(),
    )

    private fun State.toJson(): JsonObject = buildJsonObject {
        put("sources", JsonArray(sources.map { it.toJson() }))
        put("favorites", JsonArray(favorites.map { it.toJson() }))
        put("progress", JsonArray(progress.map { it.toJson() }))
        put("recent", JsonArray(recent.map { it.toJson() }))
        put("searchHistory", JsonArray(searchHistory.map { JsonPrimitive(it) }))
        put("downloads", JsonArray(downloads.map { it.toJson() }))
    }

    private fun JsonObject.toState(): State = State(
        sources = array("sources").mapNotNull { (it as? JsonObject)?.toSourceSite() },
        favorites = array("favorites").mapNotNull { (it as? JsonObject)?.toVodItem() },
        // 老版本把 key 存成 sourceId:vodId，后来又只归一空白/标点，
        // 于是换源、换线路、片名带集数后缀都会多出一条。加载时统一折算成宽松内容键，
        // 只留最新一条 —— 老用户不用手动清理历史。
        progress = array("progress")
            .mapNotNull { (it as? JsonObject)?.toProgress() }
            .filter { it.title.isNotBlank() }
            .map { it.copy(key = historyKeyOf(it.title)) }
            .groupBy { it.key }
            .values.mapNotNull { group -> group.maxByOrNull { it.updatedAt } }
            .sortedByDescending { it.updatedAt },
        // recent 同样可能被不同源的片名写法拆成多条，按内容 key 去重并保留靠前的（最新）。
        recent = array("recent")
            .mapNotNull { (it as? JsonObject)?.toVodItem() }
            .distinctBy { it.historyKey }
            .take(RECENT_LIMIT),
        searchHistory = array("searchHistory")
            .mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
            .take(SEARCH_HISTORY_LIMIT),
        // 上次退出时还在下载/排队的，重启后没法自动续（内存里的 Job 没了），
        // 标成失败让用户在下载页手动重试，避免永远卡在「下载中」。
        downloads = array("downloads")
            .mapNotNull { (it as? JsonObject)?.toDownload() }
            .map { task ->
                if (task.status == DownloadTask.Status.DOWNLOADING ||
                    task.status == DownloadTask.Status.QUEUED
                ) {
                    task.copy(status = DownloadTask.Status.FAILED, error = "应用重启，需重试")
                } else {
                    task
                }
            },
    )

    private fun SourceSite.toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("baseUrl", baseUrl)
        put("enabled", JsonPrimitive(enabled))
    }

    private fun JsonObject.toSourceSite(): SourceSite = SourceSite(
        id = str("id"),
        name = str("name"),
        baseUrl = str("baseUrl"),
        enabled = bool("enabled", fallback = true),
    )

    private fun VodItem.toJson(): JsonObject = buildJsonObject {
        put("sourceId", sourceId)
        put("sourceName", sourceName)
        put("vodId", vodId)
        put("title", title)
        put("cover", cover)
        put("remark", remark)
        put("category", category)
        put("area", area)
        put("year", year)
        put("description", description)
        put("playFrom", playFrom)
        put("playUrl", playUrl)
    }

    private fun JsonObject.toVodItem(): VodItem = VodItem(
        sourceId = str("sourceId"),
        sourceName = str("sourceName"),
        vodId = str("vodId"),
        title = str("title"),
        cover = str("cover"),
        remark = str("remark"),
        category = str("category"),
        area = str("area"),
        year = str("year"),
        description = str("description"),
        playFrom = str("playFrom"),
        playUrl = str("playUrl"),
    )

    private fun DownloadTask.toJson(): JsonObject = buildJsonObject {
        put("key", key)
        put("title", title)
        put("cover", cover)
        put("sourceId", sourceId)
        put("vodId", vodId)
        put("lineIndex", JsonPrimitive(lineIndex))
        put("episodeIndex", JsonPrimitive(episodeIndex))
        put("episodeName", episodeName)
        put("url", url)
        put("status", status.name)
        put("total", JsonPrimitive(total))
        put("done", JsonPrimitive(done))
        put("error", error)
        put("createdAt", JsonPrimitive(createdAt))
    }

    private fun JsonObject.toDownload(): DownloadTask = DownloadTask(
        key = str("key"),
        title = str("title"),
        cover = str("cover"),
        sourceId = str("sourceId"),
        vodId = str("vodId"),
        lineIndex = int("lineIndex"),
        episodeIndex = int("episodeIndex"),
        episodeName = str("episodeName"),
        url = str("url"),
        status = runCatching { DownloadTask.Status.valueOf(str("status")) }
            .getOrDefault(DownloadTask.Status.FAILED),
        total = int("total"),
        done = int("done"),
        error = str("error"),
        createdAt = long("createdAt"),
    )

    private fun JsonObject.array(key: String): List<JsonElement> =
        (get(key) as? JsonArray)?.toList() ?: emptyList()

    private fun JsonObject.str(key: String): String {
        val element = get(key) ?: return ""
        if (element === JsonNull) return ""
        return (element as? JsonPrimitive)?.content.orEmpty()
    }

    private fun JsonObject.long(key: String): Long = str(key).toLongOrNull() ?: 0L
    private fun JsonObject.int(key: String): Int = str(key).toIntOrNull() ?: 0
    private fun JsonObject.bool(key: String, fallback: Boolean): Boolean =
        str(key).toBooleanStrictOrNull() ?: fallback

    companion object {
        private const val RECENT_LIMIT = 30
        private const val SEARCH_HISTORY_LIMIT = 12
    }
}
