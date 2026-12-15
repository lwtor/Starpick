package com.starpick.app.core.api

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class ImportedSource(val name: String, val baseUrl: String)

internal data class SourceImportPlan(
    val entries: List<ImportedSource>,
    val duplicates: Int,
    val invalidLines: List<Int>,
)

internal const val MAX_SOURCE_IMPORT_LENGTH = 32_000

/** Keep endpoint equivalence in sync with the requests made by the CMS client. */
internal fun cmsVodEndpoint(baseUrl: String): String {
    val raw = baseUrl.trim().substringBefore("?").substringBefore("#").trimEnd('/')
    return when {
        raw.contains("/provide/vod") -> raw
        raw.endsWith("/api.php") -> "$raw/provide/vod"
        else -> "$raw/api.php/provide/vod"
    }
}

private val sourceAddress = Regex("""https?://[^\s\p{Zs}，、；<>]+""", RegexOption.IGNORE_CASE)
private val separators = charArrayOf(' ', '\t', ',', '，', '、', '|', '｜', ':', '：', ';', '；')
private val urlPadding = separators + charArrayOf('<', '>', '。')

private fun String.asSourceUrl(): HttpUrl? {
    if (!startsWith("http://", true) && !startsWith("https://", true)) return null
    if (any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
    return toHttpUrlOrNull()?.takeIf { it.encodedUsername.isEmpty() && it.encodedPassword.isEmpty() }
}

/** One address or a name and address per line. Never probes a server during import. */
internal fun planSourceImport(text: String, existingUrls: Iterable<String>): SourceImportPlan {
    val known = existingUrls.mapNotNullTo(mutableSetOf()) {
        it.trim().asSourceUrl()?.let { url -> cmsVodEndpoint(url.toString()).toHttpUrlOrNull() }
    }
    val entries = mutableListOf<ImportedSource>()
    val invalidLines = mutableListOf<Int>()
    var duplicates = 0
    text.lineSequence().forEachIndexed { index, raw ->
        val line = raw.trim().removePrefix("\uFEFF").trim()
        if (line.isBlank() || line.startsWith('#')) return@forEachIndexed
        val matches = sourceAddress.findAll(line).take(2).toList()
        val address = matches.singleOrNull()
        val url = address?.value?.trimEnd(*urlPadding)?.asSourceUrl()
        if (address == null || url == null || line.substring(address.range.last + 1).trim(*urlPadding).isNotEmpty()) {
            invalidLines += index + 1
            return@forEachIndexed
        }
        val baseUrl = url.newBuilder().query(null).fragment(null).build().toString().trimEnd('/')
        val key = cmsVodEndpoint(baseUrl).toHttpUrlOrNull()
        if (key == null) {
            invalidLines += index + 1
        } else if (!known.add(key)) {
            duplicates++
        } else {
            val name = line.substring(0, address.range.first).trim(*separators, '<').ifBlank { url.host }
            entries += ImportedSource(name, baseUrl)
        }
    }
    return SourceImportPlan(entries, duplicates, invalidLines)
}
