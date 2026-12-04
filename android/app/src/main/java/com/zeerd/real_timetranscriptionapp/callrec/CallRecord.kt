package com.zeerd.real_timetranscriptionapp.callrec

import org.json.JSONArray
import org.json.JSONObject

/**
 * 一条通话录音（对应 /storage/emulated/0/MIUI/sound_recorder/call_rec/ 下的一个 mp3）。
 */
data class CallRecord(
    val fileName: String,
    val filePath: String,
    // 联系人名（无法识别时为空字符串）
    val contactName: String,
    // 号码（从括号里解析，缺失时回退到文件名前缀）
    val phoneNumber: String,
    // 通话开始时间（毫秒时间戳，来自文件名里的 yyyyMMddHHmmss）
    val startTimeMs: Long,
    val sizeBytes: Long,
    val durationMs: Long,
    val checkState: AnalysisState = AnalysisState.NONE,
    val result: CallAnalysisResult? = null,
    val errorMessage: String? = null,
    // 分析过程中的实时转写（不落盘），用于边转写边给用户看
    val partialTranscript: String = "",
    // 边转写边推断出的初步意图（不断刷新，最终以 result.intent 为准）
    val partialIntent: String = ""
) {
    val id: String get() = fileName

    // 列表中显示的标题：有联系人名就用名字，否则用号码
    val displayTitle: String
        get() = contactName.ifBlank { phoneNumber.ifBlank { fileName.removeSuffix(".mp3") } }
}

enum class AnalysisState {
    NONE,       // 尚未分析
    QUEUED,     // 排队中
    RUNNING,    // 分析中
    DONE,       // 已出结果
    FAILED      // 失败
}

/**
 * 单条通话的分析结果：意图、分类、大纲、待办等。
 * 由本地或远程 LLM 产出；LLM 不可用时由规则引擎兜底（source 字段标明）。
 */
data class CallAnalysisResult(
    val intent: String = "",
    val category: String = "其他",
    val summary: String = "",
    val outline: List<String> = emptyList(),
    val actionItems: List<String> = emptyList(),
    val sentiment: String = "中性",
    val urgency: String = "低",
    val transcript: String = "",
    val source: String = "rule",     // "llm"（本地）/ "remote"（远程）/ "rule"
    val analyzedAtMs: Long = System.currentTimeMillis(),
    val asrCostMs: Long = 0,
    val llmCostMs: Long = 0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("intent", intent)
        put("category", category)
        put("summary", summary)
        put("outline", JSONArray(outline))
        put("actionItems", JSONArray(actionItems))
        put("sentiment", sentiment)
        put("urgency", urgency)
        put("transcript", transcript)
        put("source", source)
        put("analyzedAtMs", analyzedAtMs)
        put("asrCostMs", asrCostMs)
        put("llmCostMs", llmCostMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): CallAnalysisResult = CallAnalysisResult(
            intent = obj.optString("intent"),
            category = obj.optString("category", "其他"),
            summary = obj.optString("summary"),
            outline = obj.optJSONArray("outline").toStringList(),
            actionItems = obj.optJSONArray("actionItems").toStringList(),
            sentiment = obj.optString("sentiment", "中性"),
            urgency = obj.optString("urgency", "低"),
            transcript = obj.optString("transcript"),
            source = obj.optString("source", "rule"),
            analyzedAtMs = obj.optLong("analyzedAtMs"),
            asrCostMs = obj.optLong("asrCostMs"),
            llmCostMs = obj.optLong("llmCostMs")
        )
    }
}

private fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    val out = ArrayList<String>(length())
    for (i in 0 until length()) {
        val s = optString(i)
        if (s.isNotBlank()) out.add(s)
    }
    return out
}