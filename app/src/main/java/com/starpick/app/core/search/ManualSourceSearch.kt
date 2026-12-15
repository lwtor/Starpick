package com.starpick.app.core.search

import com.starpick.app.core.model.DoubanSubject
import com.starpick.app.core.model.SearchGroup
import com.starpick.app.core.model.SourceSite
import com.starpick.app.core.model.VodItem
import com.starpick.app.core.model.groupKeyOf
import com.starpick.app.core.search.match.hasDerivativeTag
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull

private val formatNoise = Regex("[\\s\\p{Z}·•・‧:：.．\\-—_／/]+")
private val yearSuffix = Regex("""[(（\[【]((?:19|20)\d{2})[)）\]】]$""")
private val yearField = Regex("""^(?:19|20)\d{2}$""")
private val supplementalCategory = Regex("纪录|记录片|真人秀|综艺|documentary|reality", RegexOption.IGNORE_CASE)
private val punctuatedCjk = Regex("""[\p{IsHan}]{3,16}""")

private const val MAX_EXTRA_REQUESTS = 8
private const val MAX_VARIANTS = 2
private const val METADATA_WAIT_MS = 600L

private data class SearchTitle(val key: String, val year: String?)

private fun titleIdentity(title: String): SearchTitle {
    val raw = title.trim()
    val year = yearSuffix.find(raw)
    val base = year?.let { raw.substring(0, it.range.first) } ?: raw
    return SearchTitle(groupKeyOf(base).replace(formatNoise, ""), year?.groupValues?.get(1))
}

private fun VodItem.yearOf(): String? =
    year.trim().takeIf(yearField::matches) ?: titleIdentity(title).year

private fun VodItem.isDerivative(): Boolean = hasDerivativeTag(title) || hasDerivativeTag(category)

/** Metadata hints must identify one work by an exact known title, not a substring of a series. */
private fun trustedHint(keyword: String, hints: List<DoubanSubject>): DoubanSubject? {
    val q = titleIdentity(keyword)
    if (q.key.isEmpty()) return null
    return hints.filter {
        q.key in listOf(titleIdentity(it.title).key, titleIdentity(it.originalTitle).key) &&
            (q.year == null || q.year == it.year) &&
            hasDerivativeTag(keyword) == hasDerivativeTag(it.title)
    }.distinctBy { it.id }.singleOrNull()
}

private fun relevance(keyword: String, hint: DoubanSubject?, item: VodItem): Int {
    val q = titleIdentity(keyword)
    val itemTitle = titleIdentity(item.title)
    if (q.key.isEmpty() || itemTitle.key.isEmpty()) return 0
    if (!hasDerivativeTag(keyword) && item.isDerivative()) return -1
    val year = item.yearOf()
    if (q.year != null && year != q.year) return 0
    if (itemTitle.key == q.key) return 4
    if (hint != null && (hint.year.isBlank() || hint.year == year) &&
        itemTitle.key in listOf(titleIdentity(hint.title).key, titleIdentity(hint.originalTitle).key)
    ) return 3
    if (q.key.length >= 2 && itemTitle.key.startsWith(q.key)) return 2
    if (q.key.length >= 2 && itemTitle.key.contains(q.key)) return 1
    return 0
}

private fun variantsFor(keyword: String, hint: DoubanSubject?): List<String> {
    val raw = keyword.trim()
    val base = yearSuffix.replace(raw, "").trim()
    val compact = base.replace(formatNoise, "")
    val terms = linkedSetOf(raw)
    hint?.let {
        terms += it.title.trim()
        terms += it.originalTitle.trim()
    }
    terms += base
    terms += compact
    // Two likely boundaries, not one request for every character in the title.
    if (base == compact && punctuatedCjk.matches(compact)) {
        for (at in listOf(2, 3, 1).filter { it < compact.length }.take(MAX_VARIANTS)) terms += compact.substring(0, at) + "·" + compact.substring(at)
    }
    return terms.filter { it.isNotBlank() && it != raw }.take(MAX_VARIANTS)
}

internal fun rankManualSearch(
    outcome: SearchOutcome,
    keyword: String,
    hints: List<DoubanSubject> = emptyList(),
): SearchOutcome {
    val hint = trustedHint(keyword, hints)
    val ranked = outcome.items.groupBy {
        Triple(titleIdentity(it.title).key, it.yearOf(), it.isDerivative())
    }.values.map { items ->
        val score = items.maxOf { relevance(keyword, hint, it) }
        val isSeriesMatch = score == 2
        val categories = items.map(VodItem::category).filter(String::isNotBlank)
        val bonusContent = isSeriesMatch && categories.isNotEmpty() &&
            categories.all(supplementalCategory::containsMatchIn)
        val year = if (isSeriesMatch) items.first().yearOf()?.toIntOrNull() else null
        RankedGroup(
            group = SearchGroup(items.first().title, items),
            relevance = score,
            bonusContent = bonusContent,
            seriesYear = year ?: Int.MAX_VALUE,
            sourceCount = items.map(VodItem::sourceId).distinct().size,
        )
    }.sortedWith(
        compareByDescending<RankedGroup> { it.relevance }
            // A series query commonly matches several films with the same title prefix.
            // Prefer the films in release order, not whichever installment has more mirrors.
            .thenBy { it.bonusContent }
            .thenBy { it.seriesYear }
            .thenByDescending { it.sourceCount },
    )
    return outcome.copy(groups = ranked.map { it.group })
}

private data class RankedGroup(
    val group: SearchGroup,
    val relevance: Int,
    val bonusContent: Boolean,
    val seriesYear: Int,
    val sourceCount: Int,
)

internal data class ManualSearchUpdate(
    val outcome: SearchOutcome,
    /** Only the original keyword owns pagination. Supplemental terms are first-page-only. */
    val canPageOriginal: Boolean,
)

internal fun manualSourceSearch(
    sites: List<SourceSite>,
    keyword: String,
    metadata: suspend () -> List<DoubanSubject>,
    lookup: suspend (List<SourceSite>, String) -> SearchOutcome,
): Flow<ManualSearchUpdate> = flow {
    val enabled = sites.filter { it.enabled }
    val first = lookup(enabled, keyword)
    val canPageOriginal = first.items.isNotEmpty() && first.pageCount != 1
    val firstRanked = rankManualSearch(first, keyword)
    emit(ManualSearchUpdate(firstRanked, canPageOriginal))
    if (enabled.isEmpty() || first.items.any { relevance(keyword, null, it) >= 3 }) return@flow

    val hints = withTimeoutOrNull(METADATA_WAIT_MS) { metadata() }.orEmpty()
    val hint = trustedHint(keyword, hints)
    val words = variantsFor(keyword, hint)
    // Deduplicate across both rounds. Try the best spelling across sources before spending on the next one.
    val bySource = first.items.groupBy(VodItem::sourceId)
    val targets = enabled.filterNot { site ->
        bySource[site.id].orEmpty().any { relevance(keyword, hint, it) >= 3 }
    }.sortedBy { site -> site.name in first.failedSources }
    val rounds = words.flatMap { word -> targets.map { word to it } }
        .take(MAX_EXTRA_REQUESTS)
        .groupBy({ it.first }, { it.second })
    val extras = supervisorScope {
        rounds.map { (word, selected) -> async { lookup(selected, word) } }.awaitAll()
    }
    val items = (first.items + extras.flatMap { it.items }).distinctBy(VodItem::key)
    val failures = first.failedSources.filterNot { name -> items.any { it.sourceName == name } }
    val merged = first.copy(items = items, failedSources = failures)
    val final = rankManualSearch(merged, keyword, hints)
    if (final != firstRanked) emit(ManualSearchUpdate(final, canPageOriginal))
}
