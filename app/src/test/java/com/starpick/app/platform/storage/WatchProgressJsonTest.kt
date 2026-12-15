package com.starpick.app.platform.storage

import com.starpick.app.core.model.MatchAnchor
import com.starpick.app.core.model.VodItem
import com.starpick.app.core.model.WatchProgress
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchProgressJsonTest {
    private val item = VodItem(
        sourceId = "site", sourceName = "测试源", vodId = "vod", title = "原名（国语版）", year = "2004",
    )
    private val record = WatchProgress(
        key = item.historyKey, title = item.title, cover = item.cover,
        sourceId = item.sourceId, vodId = item.vodId,
        groupIndex = 1, episodeIndex = 2, episodeName = "第3集",
        positionMs = 42000, durationMs = 120000, updatedAt = 1,
    )
    private val anchor = MatchAnchor("豆瓣片名", "2004", "Original", "123456", "https://example.com/cover.jpg")

    @Test
    fun `restored history route uses exact Douban id not the CMS title`() {
        val enriched = record.copy(doubanAnchor = anchor)
        val restored = Json.parseToJsonElement(enriched.toJson().toString()).jsonObject.toProgress()
        assertEquals(enriched, restored)
        assertEquals(anchor, restored.resumeAnchor(item))
    }

    @Test
    fun `legacy and invalid anchors still use source title without losing playback`() {
        val legacy = record.toJson().toProgress()
        val invalid = Json.parseToJsonElement(
            record.toJson().toString().removeSuffix("}") + ""","doubanAnchor":{"id":""}}""",
        ).jsonObject.toProgress()
        for (restored in listOf(legacy, invalid)) {
            assertEquals(record, restored)
            assertEquals(MatchAnchor(item.title, item.year), restored.resumeAnchor(item))
        }
    }

    @Test
    fun `missing Douban result cannot erase existing identity for the same source item`() {
        val previous = record.copy(doubanAnchor = anchor)
        assertEquals(anchor, record.withPreviousDoubanAnchor(previous).doubanAnchor)
        assertNull(record.copy(vodId = "another").withPreviousDoubanAnchor(previous).doubanAnchor)
        val checked = record.copy(doubanAnchor = anchor.copy(doubanId = "999999"))
        assertEquals(checked, checked.withPreviousDoubanAnchor(previous))
    }
}
