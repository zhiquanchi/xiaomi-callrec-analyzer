package com.zeerd.real_timetranscriptionapp.callrec

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 一条通话的完整分析：ASR 转写 → 本地 LLM 出意图/大纲 → 解析 JSON。
 *
 * LLM 不可用（未下载模型 / 引擎初始化失败）时自动退化为规则分析，
 * 保证界面上始终有分类和大纲，而不是空白。
 */
class CallAnalyzer(
    private val transcriber: CallTranscriber,
    private val llmInvoker: LlmInvoker?
) {

    /** 抽象一下，便于在没有 LLM 模型时传 null，也便于单元测试。 */
    fun interface LlmInvoker {
        suspend fun invoke(systemPrompt: String, userPrompt: String): String
    }

    data class Progress(
        val stage: String,
        val fraction: Float
    )

    suspend fun analyze(
        record: CallRecord,
        onProgress: (Progress) -> Unit = {}
    ): CallAnalysisResult = withContext(Dispatchers.Default) {
        onProgress(Progress("正在转写…", 0f))
        val asrStart = System.currentTimeMillis()
        val transcript = transcriber.transcribe(
            file = File(record.filePath),
            durationMs = record.durationMs,
            onProgress = { p -> onProgress(Progress("正在转写…", p * 0.7f)) }
        )
        val asrCost = System.currentTimeMillis() - asrStart

        if (transcript.text.isBlank()) {
            return@withContext CallAnalysisResult(
                intent = "无有效语音",
                category = "其他",
                summary = "这段录音没有识别到可用的语音内容（可能是静音、未接通或录音失败）。",
                outline = listOf("录音时长 ${record.durationMs / 1000} 秒", "未识别到语音"),
                transcript = "",
                source = "rule",
                asrCostMs = asrCost
            )
        }

        var llmCost = 0L
        if (llmInvoker != null) {
            onProgress(Progress("本地模型分析中…", 0.75f))
            val llmStart = System.currentTimeMillis()
            val raw = runCatching {
                llmInvoker.invoke(systemPrompt(), buildUserPrompt(record, transcript.text))
            }.getOrNull().orEmpty()
            llmCost = System.currentTimeMillis() - llmStart

            val parsed = parseJson(raw)
            if (parsed != null) {
                return@withContext parsed.copy(
                    transcript = transcript.text,
                    source = "llm",
                    asrCostMs = asrCost,
                    llmCostMs = llmCost,
                    analyzedAtMs = System.currentTimeMillis()
                )
            }
            Log.w(TAG, "LLM 输出无法解析为 JSON，退化为规则分析：${raw.take(120)}")
        }

        ruleBased(record, transcript.text).copy(
            source = "rule",
            asrCostMs = asrCost,
            llmCostMs = llmCost
        )
    }

    private fun systemPrompt(): String = """
        你是通话录音分析助手。你会收到一段电话通话的语音转写文本和联系人信息。
        你的任务是判断这通电话的意图，并给出结构化大纲。
        必须只输出一个 JSON 对象，不要输出解释、不要用 Markdown 代码块。
        JSON 字段：
        - intent: 一句话概括来电/去电目的（20 字以内）
        - category: 从 [快递物流, 外卖生鲜, 银行金融, 保险理财, 房产中介, 求职招聘, 政务公共服务, 电商客服, 运营商, 推销骚扰, 亲友, 工作同事, 医疗健康, 其他] 中选一个
        - summary: 2-3 句话摘要
        - outline: 字符串数组，3-6 条要点（谁说/讨论了什么/结论）
        - actionItems: 字符串数组，需要跟进的事项；没有就空数组
        - sentiment: 正面/中性/负面
        - urgency: 高/中/低
    """.trimIndent()

    private fun buildUserPrompt(record: CallRecord, transcript: String): String {
        val clipped = clipTranscript(transcript)
        return buildString {
            appendLine("联系人：${record.displayTitle}")
            if (record.phoneNumber.isNotBlank()) appendLine("号码：${record.phoneNumber}")
            appendLine("通话时间：${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(record.startTimeMs))}")
            appendLine("通话时长：${record.durationMs / 1000} 秒")
            appendLine("转写文本：")
            append(clipped)
            appendLine()
            append("请输出 JSON：")
        }
    }

    /** 超长录音只保留开头和结尾，中间截断，避免超过本地小模型的上下文。 */
    private fun clipTranscript(text: String): String {
        if (text.length <= MAX_TRANSCRIPT_CHARS) return text
        val head = MAX_TRANSCRIPT_CHARS * 2 / 3
        val tail = MAX_TRANSCRIPT_CHARS - head
        return text.take(head) + "\n……（中间省略 ${text.length - MAX_TRANSCRIPT_CHARS} 字）……\n" + text.takeLast(tail)
    }

    private fun parseJson(raw: String): CallAnalysisResult? {
        if (raw.isBlank()) return null
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching {
            val obj = JSONObject(raw.substring(start, end + 1))
            CallAnalysisResult(
                intent = obj.optString("intent").ifBlank { "未判断" },
                category = normalizeCategory(obj.optString("category")),
                summary = obj.optString("summary"),
                outline = obj.optJSONArray("outline").toStringListSafe(),
                actionItems = obj.optJSONArray("actionItems").toStringListSafe(),
                sentiment = obj.optString("sentiment", "中性"),
                urgency = obj.optString("urgency", "低"),
                transcript = ""
            )
        }.getOrNull()
    }

    private fun JSONArray?.toStringListSafe(): List<String> {
        if (this == null) return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until length()) {
            val s = optString(i).trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    private fun normalizeCategory(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) return "其他"
        val known = listOf(
            "快递物流", "外卖生鲜", "银行金融", "保险理财", "房产中介", "求职招聘",
            "政务公共服务", "电商客服", "运营商", "推销骚扰", "亲友", "工作同事", "医疗健康", "其他"
        )
        return known.firstOrNull { value.contains(it) } ?: value.take(8)
    }

    companion object {
        private const val TAG = "CallAnalyzer"
        private const val MAX_TRANSCRIPT_CHARS = 3000
        private val CATEGORY_KEYWORDS: List<Pair<String, List<String>>> = listOf(
            "快递物流" to listOf("快递", "顺丰", "中通", "圆通", "申通", "韵达", "极兔", "德邦", "邮政", "菜鸟", "驿站", "派件", "取件", "包裹"),
            "外卖生鲜" to listOf("美团", "饿了么", "外卖", "配送", "骑手", "餐"),
            "银行金融" to listOf("银行", "信用卡", "还款", "贷款", "花呗", "借呗", "支付宝", "分期", "额度", "逾期", "征信"),
            "保险理财" to listOf("保险", "理财", "基金", "投保", "退保", "收益"),
            "房产中介" to listOf("房产", "中介", "看房", "租房", "买房", "楼盘", "房东"),
            "求职招聘" to listOf("面试", "招聘", "简历", "岗位", "入职", "hr", "猎头", "薪资"),
            "政务公共服务" to listOf("12345", "政务", "医保", "社保", "公积金", "街道", "社区", "派出所", "仲裁", "投诉"),
            "电商客服" to listOf("淘宝", "拼多多", "京东", "订单", "退款", "售后", "商家"),
            "运营商" to listOf("移动", "联通", "电信", "宽带", "流量", "套餐"),
            "推销骚扰" to listOf("推销", "广告", "优惠", "活动", "中奖", "贷款", "课程", "加盟")
        )

        fun ruleBased(record: CallRecord, transcript: String): CallAnalysisResult {
            val haystack = (record.displayTitle + " " + transcript)
            val category = CATEGORY_KEYWORDS.firstOrNull { (_, words) ->
                words.any { haystack.contains(it, ignoreCase = true) }
            }?.first ?: "其他"

            val sentences = transcript
                .split(Regex("[。！？!?；;\\n]"))
                .map { it.trim() }
                .filter { it.length >= 4 }
            val outline = sentences.take(6).ifEmpty { listOf("转写内容过短，无法提取要点") }

            val intent = when (category) {
                "快递物流" -> "快递派送/取件沟通"
                "外卖生鲜" -> "外卖配送沟通"
                "银行金融" -> "银行业务/账务沟通"
                "保险理财" -> "保险理财推销或咨询"
                "房产中介" -> "房产租售沟通"
                "求职招聘" -> "求职/招聘沟通"
                "政务公共服务" -> "政务或公共服务咨询"
                "电商客服" -> "电商订单售后沟通"
                "运营商" -> "运营商业务沟通"
                "推销骚扰" -> "营销推销来电"
                else -> sentences.firstOrNull()?.take(20) ?: "通话内容"
            }

            return CallAnalysisResult(
                intent = intent,
                category = category,
                summary = sentences.take(3).joinToString("。").ifBlank { "（无摘要）" },
                outline = outline,
                actionItems = emptyList(),
                sentiment = "中性",
                urgency = "低",
                transcript = transcript
            )
        }
    }
}