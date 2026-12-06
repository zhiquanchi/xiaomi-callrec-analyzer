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
    private val llmInvoker: LlmInvoker?,
    private val intentCatalog: IntentCatalog? = null,
    // 轻量「边转写边判意图」用的调用器（输出很短，独立于最终分析）
    private val quickInvoker: LlmInvoker? = null,
    // 最终分析结果来源标记："llm"（本地）/ "remote"（远程）
    private val llmSource: String = "llm"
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
        onProgress: (Progress) -> Unit = {},
        onPartialTranscript: (String) -> Unit = {}
    ): CallAnalysisResult = withContext(Dispatchers.Default) {
        onProgress(Progress("正在转写…", 0f))
        val asrStart = System.currentTimeMillis()
        val transcript = transcriber.transcribe(
            file = File(record.filePath),
            durationMs = record.durationMs,
            onProgress = { p -> onProgress(Progress("正在转写…", p * 0.7f)) },
            onPartialText = onPartialTranscript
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
            onProgress(Progress(if (llmSource == "remote") "远程模型分析中…" else "本地模型分析中…", 0.75f))
            val llmStart = System.currentTimeMillis()
            val raw = runCatching {
                llmInvoker.invoke(
                    CallAnalysisPrompt.system(),
                    CallAnalysisPrompt.user(record, clipTranscript(transcript.text))
                )
            }.onFailure {
                Log.w(TAG, "LLM 调用失败（来源=$llmSource），退化为规则分析", it)
            }.getOrNull().orEmpty()
            llmCost = System.currentTimeMillis() - llmStart

            val parsed = parseJson(raw, transcript.text)
            if (parsed != null) {
                intentCatalog?.record(parsed.intent)
                return@withContext parsed.copy(
                    transcript = transcript.text,
                    source = llmSource,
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

    /** 用部分转写快速猜一个意图，给用户「边听边看」的即时反馈。 */
    suspend fun quickIntent(partialTranscript: String): String? {
        val inv = quickInvoker ?: return null
        if (partialTranscript.length < 30) return null
        val raw = runCatching {
            inv.invoke(
                "你是电话意图判断器。只依据当前转写判断说话双方要解决的问题或请求，输出不超过14字的意图短语；不要猜测、套用固定模板或参考其他通话。只输出短语，不要解释、不要JSON、不要标点。",
                "当前通话的部分转写（唯一依据）：\n<<<转写开始>>>\n$partialTranscript\n<<<转写结束>>>\n意图："
            )
        }.getOrNull().orEmpty()
        val cleaned = raw
            .replace(Regex("```[a-zA-Z]*"), "")
            .replace(Regex("<[^>]{1,16}>"), "")      // 去掉 <eop>、</s>、<|im_end|> 之类
            .replace(Regex("[\n\r]+"), " ")
            .trim()
            .trim('。', '，', ',', '.', '"', '“', '”', '：', ':')
            .take(24)
            .trim()
        return cleaned.ifBlank { null }
    }

    /** 超长录音只保留开头和结尾，中间截断，避免超过本地小模型的上下文。 */
    private fun clipTranscript(text: String): String {
        if (text.length <= MAX_TRANSCRIPT_CHARS) return text
        val head = MAX_TRANSCRIPT_CHARS * 2 / 3
        val tail = MAX_TRANSCRIPT_CHARS - head
        return text.take(head) + "\n……（中间省略 ${text.length - MAX_TRANSCRIPT_CHARS} 字）……\n" + text.takeLast(tail)
    }

    private fun parseJson(raw: String, transcript: String): CallAnalysisResult? {
        if (raw.isBlank()) return null
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching {
            val obj = JSONObject(raw.substring(start, end + 1))
            val result = CallAnalysisResult(
                intent = obj.optString("intent").ifBlank { "未判断" },
                category = normalizeCategory(obj.optString("category")),
                summary = obj.optString("summary"),
                outline = obj.optJSONArray("outline").toStringListSafe(),
                actionItems = obj.optJSONArray("actionItems").toStringListSafe(),
                sentiment = obj.optString("sentiment", "中性"),
                urgency = obj.optString("urgency", "低"),
                transcript = ""
            )
            sanitize(result, transcript)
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

    /**
     * 1B 小模型常把分类名直接写进 intent / outline，或把摘要原样抄进大纲。
     * 这里做一次清洗，保证界面上永远是「一句话意图 + 若干条具体要点」。
     */
    private fun sanitize(result: CallAnalysisResult, transcript: String): CallAnalysisResult {
        val categoryNames = setOf(
            "快递物流", "外卖生鲜", "银行金融", "保险理财", "房产中介", "求职招聘",
            "政务公共服务", "电商客服", "运营商", "推销骚扰", "亲友", "工作同事", "医疗健康", "其他"
        )
        var intent = result.intent.trim()
        if (intent.length < 4 || categoryNames.contains(intent)) {
            intent = result.summary
                .split(Regex("[。！？；\n]"))
                .firstOrNull { it.isNotBlank() }
                ?.take(24) ?: "通话内容"
        }

        val summaryText = result.summary.trim()
        val outline = LinkedHashSet<String>()
        for (item in result.outline) {
            val trimmed = item.trim().trimStart('•', '-', '*').trim()
            if (trimmed.length < 2) continue
            if (categoryNames.contains(trimmed)) continue
            // 去掉「照抄摘要」和「摘要的碎片」
            if (summaryText.isNotEmpty() && (trimmed == summaryText || summaryText.contains(trimmed))) continue
            val head = trimmed.take(8)
            if (head.length >= 6 && summaryText.contains(head)) continue
            if (outline.any { it.contains(trimmed) || trimmed.contains(it) }) continue
            outline.add(trimmed)
        }
        // 小模型经常只给 1 条，用转写句子补齐到 3 条
        if (outline.size < 3) {
            transcript.split(Regex("[。！？；\n]"))
                .map { it.trim().trimStart('•', '-', '*') }
                .filter { it.length >= 6 && it != summaryText && !summaryText.contains(it) }
                .forEach { if (outline.size < 4) outline.add(it) }
        }

        return result.copy(intent = intent, outline = outline.toList().take(6))
    }

    private fun normalizeCategory(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) return "其他"
        val known = listOf(
            "快递物流", "外卖生鲜", "银行金融", "保险理财", "房产中介", "求职招聘",
            "政务公共服务", "电商客服", "运营商", "推销骚扰", "亲友", "工作同事", "医疗健康", "其他"
        )
        known.firstOrNull { value.contains(it) || it.contains(value) }?.let { return it }
        // 模型不受固定枚举限制，用同义词往已知分类上靠
        val synonyms = mapOf(
            "电信" to "运营商", "移动" to "运营商", "联通" to "运营商", "通信" to "运营商", "宽带" to "运营商",
            "快递" to "快递物流", "物流" to "快递物流", "配送" to "快递物流",
            "金融" to "银行金融", "银行" to "银行金融", "贷款" to "银行金融",
            "外卖" to "外卖生鲜", "餐饮" to "外卖生鲜",
            "招聘" to "求职招聘", "求职" to "求职招聘", "面试" to "求职招聘",
            "房产" to "房产中介", "中介" to "房产中介",
            "保险" to "保险理财", "理财" to "保险理财",
            "政务" to "政务公共服务", "医疗" to "医疗健康",
            "电商" to "电商客服", "客服" to "电商客服",
            "推销" to "推销骚扰", "营销" to "推销骚扰",
            "家人" to "亲友", "同事" to "工作同事"
        )
        synonyms.entries.firstOrNull { value.contains(it.key) }?.let { return it.value }
        return value.take(8)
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