package com.starpick.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.starpick.app.core.api.CmsV10Api
import com.starpick.app.core.api.DoubanApi
import com.starpick.app.core.api.StreamResolver
import com.starpick.app.core.search.SearchAggregator
import com.starpick.app.platform.createHttpClient
import com.starpick.app.platform.createOkHttpClient
import com.starpick.app.platform.storage.StarpickStore
import dev.veneranative.updater.InstallResult
import dev.veneranative.updater.ReleaseAsset
import dev.veneranative.updater.ReleaseVersionResolver
import dev.veneranative.updater.UpdateCheck
import dev.veneranative.updater.Updater
import dev.veneranative.updater.UpdaterConfig
import dev.veneranative.updater.UpdaterStrings
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * 应用内更新的界面状态。自己维护而不是直接用库的 [dev.veneranative.updater.UpdateStatus]：
 * 后者只有「有更新 / 已下载」两档，没有下载进度，也没法表达「检查中 / 失败原因」。
 */
sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val tag: String) : UpdateUiState
    data class Available(
        val versionCode: Long,
        val tag: String,
        val asset: ReleaseAsset,
    ) : UpdateUiState
    data class Downloading(
        val fraction: Float?,
        val bytes: Long,
        val totalBytes: Long?,
        /** 最近几秒的平均下载速度（字节/秒），0 表示还没测出第一段速度。 */
        val bytesPerSecond: Long = 0L,
    ) : UpdateUiState
    data class Ready(val versionCode: Long, val file: File) : UpdateUiState
    data class Failed(val message: String) : UpdateUiState
}

class StarpickApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        configureImageLoader()
        container = AppContainer(this)
        container.checkUpdate()
        // 预热磁盘缓存：首次创建 SimpleCache 要打开 SQLite，别让它落在第一帧播放上。
        container.appScope.launch { runCatching { container.mediaCache } }
    }

    /**
     * 配置 Coil 全局 ImageLoader：豆瓣图片服务器（doubanio.com）有防盗链，
     * 需要带 Referer 才能加载封面。这里用带拦截器的 OkHttpClient 统一注入。
     */
    private fun configureImageLoader() {
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .addInterceptor { chain ->
                val request = chain.request()
                val newRequest = if (request.url.host.contains("doubanio.com")) {
                    request.newBuilder()
                        .header("Referer", "https://movie.douban.com/")
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) Starpick/0.4")
                        .build()
                } else {
                    request
                }
                chain.proceed(newRequest)
            }
            .build()

        SingletonImageLoader.setSafe { context ->
            ImageLoader.Builder(context)
                .components {
                    add(OkHttpNetworkFetcherFactory(callFactory = { client }))
                }
                .crossfade(true)
                .build()
        }
    }
}

/**
 * 手写的极简依赖容器。没有引入 Hilt/Koin —— 基础形态不需要，
 * 也避免把 Android 专属的注解处理器带进将来可能共享的代码里。
 */
class AppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = createHttpClient()

    /** 启动外部 Activity（浏览器下载）需要 Context，非 Activity 场景必须带 NEW_TASK。 */
    private val appContext = context.applicationContext

    val store = StarpickStore(context.applicationContext)
    val api = CmsV10Api(httpClient)
    val douban = DoubanApi(httpClient)
    val aggregator = SearchAggregator(api)

    /** 播放地址探测：把分享页 / 藏了扩展名的 HLS 地址转成播放器能直接吃的形式。 */
    val streams = StreamResolver(httpClient)

    /**
     * 已下载剧集的 m3u8 列表地址。这些列表用不带小时桶的稳定 key 缓存，
     * 这样断网时播放器解析列表仍能命中本地分片。普通「边看边缓存」仍走小时桶，
     * 避免源站换 CDN 后一直用旧地址。
     */
    private val offlineManifestUrls = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    init {
        // 重启后重新登记已下载完成的剧集，离线可播不依赖本次会话。
        appScope.launch {
            store.downloads.collect { tasks ->
                tasks.filter { it.status == com.starpick.app.core.model.DownloadTask.Status.DONE }
                    .forEach { offlineManifestUrls.add(it.url) }
            }
        }
    }

    fun registerOfflineManifest(url: String) { offlineManifestUrls.add(url) }

    /** 拉原始字节：下载器解析 m3u8 用，复用播放器同款 UA 与跨协议重定向。 */
    suspend fun fetchBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        val source = DefaultHttpDataSource.Factory()
            .setUserAgent(HTTP_USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
            .createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(url).build())
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (isActive) {
                val n = source.read(buffer, 0, buffer.size)
                if (n == -1) break
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        } finally {
            runCatching { source.close() }
        }
    }

    // ── 播放缓存（边看边缓存）──────────────────────────────────────

    /**
     * 磁盘缓存上限：取设备可用空间的 1/12，夹在 512 MB ~ 2 GB。
     *
     * 固定值要么浪费（大存储只给 512 MB），要么撑爆（小机器给 2 GB）；
     * 1/12 大约等于「用掉 8%」，留足空间给系统和其它 App。
     */
    val mediaCacheLimitBytes: Long = run {
        val available = runCatching { StatFs(appContext.cacheDir.path).availableBytes }
            .getOrDefault(0L)
        (available / 12)
            .coerceIn(256L * MB, 2048L * MB)
            // 存储特别紧张时最多只占三分之一，别把设备写满。
            .coerceAtMost((available / 3).coerceAtLeast(128L * MB))
    }

    /**
     * 边看边缓存。用的是 Media3 官方 `CacheDataSource` + `SimpleCache`，
     * 不是 AndroidVideoCache 那类本地代理库 —— 后者已停止维护、且不支持 HLS，
     * 而星匣的采集源大部分是 m3u8。
     *
     * 两点约束：
     *  - 同一目录只能有一个 SimpleCache 实例，所以挂在容器上随进程存活；
     *  - 放 external-files 而不是 cacheDir：系统空间不足时会把 cacheDir 整片删掉，
     *    索引与分片对不上会让缓存读取直接报错。
     */
    val mediaCache: SimpleCache by lazy {
        val root = appContext.getExternalFilesDir("media") ?: appContext.filesDir
        SimpleCache(
            File(root, "video-cache"),
            LeastRecentlyUsedCacheEvictor(mediaCacheLimitBytes),
            StandaloneDatabaseProvider(appContext),
        )
    }

    /** 已占用的缓存字节数（读到的是内存里的索引，很快）。 */
    val mediaCacheBytes: Long
        get() = mediaCache.cacheSpace

    /**
     * 带磁盘缓存的网络源。上游仍是原来那个「浏览器 UA + 允许跨协议重定向」的
     * HttpDataSource，行为不变，只是前面多了一层磁盘缓存：
     * 同一地址重复播放、拖动回看都不再重新下载。
     *
     * `FLAG_IGNORE_CACHE_ON_ERROR`：缓存文件损坏 / 被清掉时直接回源，而不是报错。
     */
    val cachedDataSourceFactory: CacheDataSource.Factory by lazy {
        val upstream = DefaultHttpDataSource.Factory()
            .setUserAgent(HTTP_USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        CacheDataSource.Factory()
            .setCache(mediaCache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheKeyFactory(
                object : CacheKeyFactory {
                    override fun buildCacheKey(dataSpec: DataSpec): String =
                        cacheKeyFor(dataSpec.uri.toString())
                },
            )
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** 播放列表/分片 URL 对应的缓存 key，给进度条查询「这一段是否已落盘」用。 */
    fun cacheKeyForUrl(url: String): String = cacheKeyFor(url)

    /** 已下载剧集的列表走稳定 key（离线可播），其余仍按小时桶。 */
    private fun cacheKeyFor(url: String): String =
        if (offlineManifestUrls.contains(url)) "$url#offline" else Companion.cacheKeyOf(url)

    /**
     * 主动把一个分片下载进磁盘缓存（当前位置前后 5 分钟预加载用）。
     *
     * 复用播放器那条带缓存的 DataSource：把分片完整读一遍丢掉，SimpleCache 顺带落盘，
     * 之后播放或拖动到这一段就直接命中缓存。返回 true 表示「这一段已经 OK」
     * （本来就缓存了也算），false 表示失败或被取消，调用方据此做冷却/重试。
     * 取消时立即停，没读完的临时文件不会提交成有效 span，不会污染进度条。
     */
    suspend fun prefetchSegment(url: String): Boolean = withContext(Dispatchers.IO) {
        if (!isActive) return@withContext false
        val key = cacheKeyForUrl(url)
        if (mediaCache.getCachedSpans(key).isNotEmpty()) return@withContext true
        val source = cachedDataSourceFactory.createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(url).build())
            val buffer = ByteArray(64 * 1024)
            // 只读不存：目的就是让 CacheDataSource 把字节写进 SimpleCache。
            while (isActive && source.read(buffer, 0, buffer.size) != -1) { /* discard */ }
            isActive
        } catch (t: Throwable) {
            // 单个分片失败（404 / 超时 / 断流）不能影响播放，也不能中断后面的预加载。
            false
        } finally {
            runCatching { source.close() }
        }
    }

    /** 离线下载调度器。依赖上面的缓存与数据源，放在其后初始化。 */
    val downloadManager = com.starpick.app.platform.download.DownloadManager(this)

    /** 清空播放缓存，返回释放的字节数。内部已切 IO，调用方直接 await 即可。 */
    suspend fun clearMediaCache(): Long = withContext(Dispatchers.IO) {
        val before = mediaCacheBytes
        mediaCache.keys.toList().forEach { mediaCache.removeResource(it) }
        // 缓存没了，下载任务就不能继续标「已完成」，否则用户以为能离线看却播不了。
        offlineManifestUrls.clear()
        store.clearDownloads()
        (before - mediaCacheBytes).coerceAtLeast(0L)
    }

    /**
     * GitHub Release 应用内自升级。owner/repository 指向发布 APK 的公开仓库。
     *
     * versionCode 一律由 tag `vX.Y.Z` 折算（`major*1e6 + minor*1e3 + patch`），资产的固定名
     * `Starpick.apk` 不参与版本判断。这样 api.github.com 被限流时，可以退回
     * `releases/latest/download/Starpick.apk` 这条不需要配额的通道，两条路径算出的版本号一致。
     */
    val updater: Updater = Updater.create(
        context = context.applicationContext,
        config = UpdaterConfig(
            owner = "lwtor",
            repository = "Starpick",
            fileProviderAuthority = "${context.applicationContext.packageName}.updater",
            scope = "self_update",
            versionResolver = ReleaseVersionResolver.TagScheme(),
            fallbackAssetName = "Starpick.apk",
            strings = UpdaterStrings(
                channelName = "应用更新",
                channelDescription = "显示新版本 APK 的下载进度",
                downloadTitle = "正在下载星匣新版本",
                progressFormat = "已下载 %d%%",
            ),
        ),
        httpClient = createOkHttpClient(),
    )

    /** 进程内记住已下载的包，避免每次进设置页都重新下一遍。 */
    private var downloadedApk: Pair<Long, File>? = null

    /**
     * 最近一次检查命中的 APK 资产。
     *
     * 应用内下载走 GitHub 的 302 重定向 + API 配额，遇到限流、被拦的运营商网络就会卡住；
     * 浏览器有完整的重定向与 Cookie 能力，是更稳的兜底，所以这里把资产留一份给外部下载用。
     */
    private var latestAsset: ReleaseAsset? = null

    /**
     * 可交给浏览器的 APK 直链。
     *
     * 有检查结果时用 Release 资产的真实地址；检查失败（限流 / 无网络）也退回
     * `releases/latest/download/<固定名>` —— 这条路径不查 API、永远指向最新发布，
     * 所以「浏览器下载」在任何状态下都能给出一个能用的链接。
     */
    val browserDownloadUrl: String
        get() = latestAsset?.downloadUrl ?: LATEST_APK_URL

    private val _update = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)

    /** 更新流程的唯一状态源，设置页直接渲染它。 */
    val update: StateFlow<UpdateUiState> = _update.asStateFlow()

    /**
     * 检查更新。只查不下载 —— 24 MB 的包不该在用户没同意时静默吃掉。
     * 任何结果（含失败原因）都写进 [update]，UI 只负责渲染。
     */
    fun checkUpdate() {
        val busy = _update.value is UpdateUiState.Checking ||
            _update.value is UpdateUiState.Downloading
        if (busy) return
        appScope.launch {
            _update.value = UpdateUiState.Checking
            try {
                when (val check = updater.check(BuildConfig.VERSION_CODE.toLong())) {
                    is UpdateCheck.Available -> {
                        latestAsset = check.asset
                        val cached = downloadedApk
                            ?.takeIf { it.first == check.versionCode }
                            ?.second
                            ?.takeIf { it.isFile }
                            ?: updater.cachedApk(check.versionCode)?.takeIf { it.isFile }
                        _update.value = if (cached != null) {
                            UpdateUiState.Ready(check.versionCode, cached)
                        } else {
                            UpdateUiState.Available(
                                versionCode = check.versionCode,
                                tag = check.release.tagName,
                                asset = check.asset,
                            ).also { lastAvailable = it }
                        }
                    }

                    is UpdateCheck.UpToDate ->
                        _update.value = UpdateUiState.UpToDate(check.release.tagName)

                    UpdateCheck.NoInstallableAsset ->
                        _update.value = UpdateUiState.Failed("最新发布里没有可安装的 APK")
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _update.value = UpdateUiState.Failed(friendlyUpdateError(error, "检查失败"))
            }
        }
    }

    /**
     * SDK 的异常 message 是面向开发者的英文，直接甩给用户看不懂。这里按含义收敛成几句中文；
     * 认不出的兜底成 [fallback]，并对明显的网络错误给「可改用浏览器下载」的指引。
     */
    private fun friendlyUpdateError(error: Exception, fallback: String): String {
        val raw = error.message.orEmpty()
        val networkHint = when {
            raw.contains("timeout", ignoreCase = true) ||
                raw.contains("timed out", ignoreCase = true) -> "连接超时"
            raw.contains("could not reach", ignoreCase = true) ||
                raw.contains("unreachable", ignoreCase = true) ||
                raw.contains("Failed to connect", ignoreCase = true) ||
                raw.contains("ECONNREFUSED", ignoreCase = true) -> "连不上下载服务器"
            raw.contains("no published release", ignoreCase = true) -> "暂无已发布的版本"
            raw.contains("not an Android package", ignoreCase = true) ||
                raw.contains("corrupted", ignoreCase = true) ||
                raw.contains("truncated", ignoreCase = true) -> "下载文件损坏，请重试"
            raw.contains("stalled", ignoreCase = true) -> "下载中断，请重试"
            raw.contains("rate limit", ignoreCase = true) ||
                raw.contains("403", ignoreCase = true) -> "检查太频繁，请稍后再试"
            else -> null
        }
        return when {
            networkHint != null -> "$networkHint，也可改用浏览器下载"
            raw.isBlank() -> fallback
            else -> "$fallback：$raw"
        }
    }

    /** 上一次尝试下载的版本与资产，失败后「重试」直接续传，而不是重新检查一遍。 */
    private var lastAttempt: Pair<Long, ReleaseAsset>? = null

    /** 取消后要还原成哪个状态（发现新版本的那一条），避免用户找不到重新下载的入口。 */
    private var lastAvailable: UpdateUiState.Available? = null

    private var downloadJob: Job? = null

    /**
     * 下载批次号。
     *
     * 下载器在 IO 线程回调进度，而「取消」是在主线程把状态写回去的：两边同时写 `_update`
     * 会出现「取消了又跳回下载中」。回调里比对批次号，过期批次的进度直接丢弃。
     */
    @Volatile
    private var downloadToken = 0

    /** 下载更新包。库内多连接分段下载，进度按时间节流回调（约 300ms 一次）。 */
    fun downloadUpdate(versionCode: Long, asset: ReleaseAsset) {
        if (_update.value is UpdateUiState.Downloading) return
        lastAttempt = versionCode to asset
        // 上一轮可能是刚被取消的：等它真正停下再开新一轮，否则两批会同时写同一堆 .part 文件。
        val previous = downloadJob
        val token = ++downloadToken
        downloadJob = appScope.launch {
            previous?.cancelAndJoin()
            if (token != downloadToken) return@launch
            _update.value = UpdateUiState.Downloading(
                fraction = null,
                bytes = 0L,
                totalBytes = asset.sizeBytes.takeIf { it > 0 },
            )
            try {
                val file = updater.download(asset) { progress ->
                    if (token != downloadToken) return@download
                    _update.value = UpdateUiState.Downloading(
                        fraction = progress.fraction,
                        bytes = progress.bytesDownloaded,
                        totalBytes = progress.totalBytes,
                        bytesPerSecond = progress.bytesPerSecond,
                    )
                }
                if (token != downloadToken) return@launch
                downloadedApk = versionCode to file
                // 落盘记录：进程被杀后内存变量会丢，下次冷启动靠这条让 cachedApk 命中，
                // 直接显示「待安装」而不是重新下一遍 25 MB。
                updater.rememberDownloadedApk(versionCode, file)
                _update.value = UpdateUiState.Ready(versionCode, file)
            } catch (error: Exception) {
                if (error is CancellationException) return@launch
                if (token != downloadToken) return@launch
                _update.value = UpdateUiState.Failed(friendlyUpdateError(error, "下载失败"))
            }
        }
    }

    /**
     * 取消正在进行的下载。
     *
     * 已经下好的分段文件留在本地不删：用户过一会儿再点「下载」时是续传，不是从 0 开始。
     * 这里只置取消标记，不把 job 置空 —— 下一次 [downloadUpdate] 要先 join 它，确认写完再开。
     */
    fun cancelDownload() {
        if (_update.value !is UpdateUiState.Downloading) return
        downloadToken++
        downloadJob?.cancel()
        _update.value = lastAvailable ?: UpdateUiState.Idle
    }

    /** 下载失败后的「重试」：续传上次的分段文件，省掉重复的检查与已下载的部分。 */
    fun retryDownload() {
        val attempt = lastAttempt
        if (attempt == null) checkUpdate() else downloadUpdate(attempt.first, attempt.second)
    }

    /** 交给系统安装器，用户在系统弹窗里确认。 */
    fun installUpdate(file: File): InstallResult = updater.install(file)

    /**
     * 把 APK 直链交给系统浏览器 / 下载器。
     *
     * 应用内下载要从 GitHub 302 到 objects.githubusercontent.com，还会受 API 配额影响，
     * 某些网络下会卡在 0%（之前就出过）；浏览器自带重定向、断点续传与「下载完成」通知，
     * 所以这条通道作为兜底，任何更新状态下都能用。
     *
     * @return 是否成功唤起（设备没有浏览器时为 false）
     */
    fun openDownloadInBrowser(): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(browserDownloadUrl))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { appContext.startActivity(intent) }.isSuccess
    }

    private companion object {
        /** 与 [UpdaterConfig] 里的 owner / repository / fallbackAssetName 保持一致。 */
        const val LATEST_APK_URL =
            "https://github.com/lwtor/Starpick/releases/latest/download/Starpick.apk"

        const val MB = 1024L * 1024

        /**
         * HLS / DASH 播放列表按「小时桶」做缓存 key。
         *
         * 列表本身只有几 KB，但它决定分片地址：如果永久缓存，源站换了 CDN 或重新切片后
         * 会一直用旧地址。按小时分桶既能让一集内反复拖动命中缓存，又保证跨小时自动失效。
         * 分片（.ts/.m4s/.mp4）仍按真实 URL 缓存 —— 体积的 99% 在这里，重看才算真省钱。
         */
        const val PLAYLIST_BUCKET_MS = 60L * 60L * 1000L

        const val HTTP_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/122.0 Mobile Safari/537.36"

        fun cacheKeyOf(url: String): String {
            val isPlaylist = url.contains(".m3u8", ignoreCase = true) ||
                url.contains(".mpd", ignoreCase = true)
            return if (isPlaylist) {
                "$url#${System.currentTimeMillis() / PLAYLIST_BUCKET_MS}"
            } else {
                url
            }
        }
    }
}
