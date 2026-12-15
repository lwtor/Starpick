package com.starpick.app.core.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceImportTest {
    @Test
    fun parsesTheCopyPasteFormatAndPreservesCustomEndpoint() {
        val text = "\uFEFF示例甲\thttps://a.example/provide/vod\r\n" +
            "示例乙，https://b.example/api.php/provide/vod\r\n" +
            "示例 丙 https://c.example/cms/api.php\r\n" +
            "https://d.example/"
        val result = planSourceImport(text, emptyList())
        assertEquals(listOf("示例甲", "示例乙", "示例 丙", "d.example"), result.entries.map { it.name })
        assertEquals("https://a.example/provide/vod", result.entries[0].baseUrl)
        assertEquals("https://c.example/cms/api.php/provide/vod", cmsVodEndpoint(result.entries[2].baseUrl))
        assertTrue(result.invalidLines.isEmpty())
    }

    @Test
    fun skipsPreviouslyConfiguredAndRepeatedAddresses() {
        val result = planSourceImport(
            """
            已配的 HTTPS://A.example:443/api.php/provide/vod/?ac=list#x
            第一条 https://b.example/api.php/
            第二条 https://b.example/api.php/provide/vod
            不同路径 https://b.example/provide/vod
            不同协议 http://b.example/api.php/provide/vod
            """.trimIndent(),
            listOf("https://a.example/"),
        )
        assertEquals(2, result.duplicates)
        assertEquals(listOf("第一条", "不同路径", "不同协议"), result.entries.map { it.name })
    }

    @Test
    fun reportsInvalidLineNumbersButKeepsGoodRows() {
        val result = planSourceImport(
            "\n# 忽略说明\n不是地址\nhttps://u:p@a.example\n" +
                "https://a.example https://b.example\nhttps://\nhttps://ok.example\n",
            emptyList(),
        )
        assertEquals(listOf(3, 4, 5, 6), result.invalidLines)
        assertEquals(listOf(ImportedSource("ok.example", "https://ok.example")), result.entries)
    }

    @Test
    fun anEmptyOrDuplicateOnlyPasteDoesNotCreateSources() {
        assertTrue(planSourceImport("\n# 标题\n  ", emptyList()).entries.isEmpty())
        val result = planSourceImport("https://a.example", listOf("https://a.example/api.php"))
        assertTrue(result.entries.isEmpty())
        assertEquals(1, result.duplicates)
    }
}
