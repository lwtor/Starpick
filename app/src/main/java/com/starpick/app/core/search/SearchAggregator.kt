package com.starpick.app.core.search

import com.starpick.app.core.api.CmsV10Api
import com.starpick.app.core.api.CmsPage
import com.starpick.app.core.model.DoubanSubject
import com.starpick.app.core.model.SearchGroup
import com.starpick.app.core.model.SourceSite
import com.starpick.app.core.model.VodItem
import com.starpick.app.core.parser.PlaylistParser
import com.starpick.app.core.search.match.MatchTrace
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * N 个源并行搜索：单源超时或失败不影响其他源，最后按归一标题合并展示。
 * 这是整个客户端最值得放进 KMP 共享层的一段逻辑。
 */
class SearchAggregator(private val api: CmsV10Api) {

    /**
     * N 个源并行搜索第 [page] 页：单源超时或失败不影响其他源。
     * 苹果 CMS 的 `pg` 每页条数由站点决定（常见 20 条），所以搜索页要「加载更多」时
     * 用这个逐页取，而不是一次把整站拉下来。
     */
    suspend fun search(
        sites: List<SourceSite>,
        keyword: String,
        page: Int = 1,
    ): SearchOutcome = supervisorScope {
        val jobs = sites.filter { it.enabled }.map { site ->
            async {
                val result = runCatching {
                    withTimeout(PER_SOURCE_TIMEOUT_MS) { api.searchPage(site, keyword, page) }
                }
                site to result
            }
        }
        val finished = jobs.awaitAll()
        finished.forEach { (site, result) ->
            MatchTrace.source(
                siteName = site.name,
                word = keyword,
                count = result.getOrDefault(CmsPage()).items.size,
                failed = result.isFailure,
                pageCount = result.getOrDefault(CmsPage()).pageCount,
            )
        }
        val pages = finished.map { (_, result) -> result.getOrDefault(CmsPage()) }
        SearchOutcome(
            items = pages.flatMap { it.items },
            failedSources = finished.mapNotNull { (site, result) ->
                site.name.takeIf { result.isFailure }
            },
            // 多个源的「总页数」不同，取最大的那个作保守上界：
            // 只要还有一个源可能有下一页，就允许继续翻；到底的源那一页自然返回空。
            pageCount = pages.maxOfOrNull { it.pageCount } ?: 0,
            total = pages.maxOfOrNull { it.total } ?: 0,
        )
    }

    /** UI 直接消费的形态：同名结果聚成一组，组内保留各源条目供换源。 */
    suspend fun grouped(
        sites: List<SourceSite>,
        keyword: String,
        page: Int = 1,
    ): SearchOutcome = toOutcome(search(sites, keyword, page))

    internal fun manual(
        sites: List<SourceSite>,
        keyword: String,
        metadata: suspend () -> List<DoubanSubject>,
    ): Flow<ManualSearchUpdate> =
        manualSourceSearch(sites, keyword, metadata) { targets, word -> search(targets, word) }

    /**
     * 带写法规避的搜索：先用原词搜，落空时再并发补搜词形变体。
     *
     * 苹果 CMS 用标题子串匹配，用户「哈利波特」搜不到写成「哈利·波特」的片，
     * 是实测量子源 / dytt 源上真实发生的高频落空原因。原词命中时这条路径零额外开销。
     *
     * 补搜范围由 [fillSilentSources] 决定，两条路径的取舍不同：
     *  - false（手动搜索）：仅当**全部源**都零结果才补。用户能自己换个词再搜，
     *    不该为少数沉默源多等一轮。
     *  - true（豆瓣 → 详情）：只要还有源没返回结果就补，而且只补这些沉默的源。
     *    这条路径用户没有「换个词重搜」的手段，必须尽力找齐。
     *
     * 翻页（[page] > 1）一律不补偿：否则不同词的第 2 页会混进同一份结果、重复且无序。
     *
     * @param aliases 原名 / 别名等额外候选词，只在补搜阶段参与。
     */
    suspend fun groupedWithVariants(
        sites: List<SourceSite>,
        keyword: String,
        page: Int = 1,
        aliases: List<String> = emptyList(),
        fillSilentSources: Boolean = false,
    ): SearchOutcome {
        MatchTrace.begin("搜索「$keyword」第 $page 页")
        return try {
            supervisorScope {
                val first = search(sites, keyword, page)
                if (page > 1) return@supervisorScope toOutcome(first)

                // 手动搜索：原词已经有结果就收工。
                if (!fillSilentSources && first.items.isNotEmpty()) {
                    return@supervisorScope toOutcome(first)
                }

                // 只对没返回结果的源补搜：已命中的源不再打扰，既不浪费请求，
                // 也不会把已经拿到的结果换成一个写法变体下的近似条目。
                val targets = if (fillSilentSources) {
                    val answered = first.items.map { it.sourceId }.toSet()
                    sites.filter { it.enabled && it.id !in answered }
                } else {
                    sites
                }
                if (targets.isEmpty()) return@supervisorScope toOutcome(first)

                val variants = SearchTerms.variants(keyword, aliases).drop(1) // 第 1 个是原词，已搜过
                if (variants.isEmpty()) return@supervisorScope toOutcome(first)
                MatchTrace.keywords(keyword, variants)

                // 每个变体都对目标源搜一轮；变体之间并发，单源超时由 search() 内部兜住。
                val rounds = variants.map { variant ->
                    async {
                        runCatching {
                            withTimeout(PER_SOURCE_TIMEOUT_MS) { search(targets, variant, page) }
                        }.getOrDefault(SearchOutcome())
                    }
                }.awaitAll()

                val items = mutableListOf<VodItem>()
                val seen = HashSet<String>()
                val failed = LinkedHashSet(first.failedSources)
                (listOf(first) + rounds).forEach { outcome ->
                    outcome.items.forEach { if (seen.add(it.key)) items += it }
                    failed.addAll(outcome.failedSources)
                }
                toOutcome(
                    SearchOutcome(
                        items = items,
                        failedSources = failed.toList(),
                        pageCount = first.pageCount,
                        total = first.total,
                    ),
                )
            }
        } finally {
            MatchTrace.end()
        }
    }

    /**
     * 把多页结果合成一份：按 `sourceId:vodId` 去掉跨页重复（不同站调整分页时会重复），
     * 再按标题重新分组、按源数量排序。翻页时调用方只保留合并后的这一份。
     */
    fun merge(outcomes: List<SearchOutcome>): SearchOutcome {
        val items = outcomes.flatMap { it.items }.distinctBy { it.key }
        return toOutcome(
            SearchOutcome(
                items = items,
                failedSources = outcomes.flatMap { it.failedSources }.distinct(),
                pageCount = outcomes.maxOfOrNull { it.pageCount } ?: 0,
                total = outcomes.maxOfOrNull { it.total } ?: 0,
            ),
        )
    }

    /**
     * 逐源推送的版本：每个源返回就 emit 一次「当前已收集到的全部结果」。
     *
     * 详情页要等所有源（单源最长 8 秒）才显示太慢，用这个可以先拿第一个命中的源
     * 就把页面开出来，剩下的源在后面对比补齐。
     */
    fun progressive(sites: List<SourceSite>, keyword: String): Flow<SearchOutcome> = channelFlow {
        val enabled = sites.filter { it.enabled }
        if (enabled.isEmpty()) {
            send(SearchOutcome())
            return@channelFlow
        }
        val lock = Mutex()
        val items = mutableListOf<VodItem>()
        val failed = mutableListOf<String>()
        supervisorScope {
            enabled.forEach { site ->
                launch {
                    val result = runCatching {
                        withTimeout(PER_SOURCE_TIMEOUT_MS) { api.search(site, keyword) }
                    }
                    // 只在锁内更新/取快照，emit 放到锁外，避免挂起时占着锁。
                    val snapshot = lock.withLock {
                        result.onSuccess { items += it }.onFailure { failed += site.name }
                        items.toList() to failed.toList()
                    }
                    send(toOutcome(SearchOutcome(snapshot.first, failedSources = snapshot.second)))
                }
            }
        }
    }

    private fun toOutcome(outcome: SearchOutcome): SearchOutcome {
        val groups = outcome.items
            .groupBy { PlaylistParser.normalizeTitle(it.title) }
            .map { (_, items) -> SearchGroup(items.first().title, items) }
            .sortedByDescending { it.items.size }
        return outcome.copy(groups = groups)
    }

    companion object {
        private const val PER_SOURCE_TIMEOUT_MS = 8_000L
    }
}

data class SearchOutcome(
    val items: List<VodItem> = emptyList(),
    val groups: List<SearchGroup> = emptyList(),
    val failedSources: List<String> = emptyList(),
    /** 源站声明的总页数，取所有源里最大的；0 表示都不知道。 */
    val pageCount: Int = 0,
    /** 源站声明的总条数，用于日志判断「是不是压根没搜到」。 */
    val total: Int = 0,
)
