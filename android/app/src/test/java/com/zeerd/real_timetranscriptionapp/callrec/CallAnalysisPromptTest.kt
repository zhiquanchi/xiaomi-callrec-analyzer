package com.zeerd.real_timetranscriptionapp.callrec

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallAnalysisPromptTest {
    @Test
    fun promptsDoNotExposeHistoricalIntentCatalogOrCategoryExamples() {
        val record = CallRecord(
            fileName = "Alice_20261206120000.mp3",
            filePath = "/tmp/call.mp3",
            contactName = "Alice",
            phoneNumber = "123456",
            startTimeMs = 0L,
            sizeBytes = 0L,
            durationMs = 60_000L
        )
        val transcript = "我打电话想确认下上周提交的报销什么时候能到账。"

        val systemPrompt = CallAnalysisPrompt.system()
        val userPrompt = CallAnalysisPrompt.user(record, transcript)

        assertTrue(userPrompt.contains(transcript))
        assertTrue(userPrompt.contains("本通电话转写文本"))
        assertFalse(userPrompt.contains("已知意图"))
        assertFalse(systemPrompt.contains("快递物流"))
        assertFalse(systemPrompt.contains("外卖生鲜"))
        assertFalse(systemPrompt.contains("通知快递已放到驿站"))
        assertTrue(systemPrompt.contains("不得参考其他通话、历史意图或固定模板"))
    }
}
