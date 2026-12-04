package com.zeerd.real_timetranscriptionapp.callrec

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import com.zeerd.real_timetranscriptionapp.LocalLlmManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 推理后端对比：LiteRT-LM（MiniCPM5-1B, GPU）vs MNN-LLM（Qwen2.5-1.5B, CPU）。
 *
 * 注意：MNN 官方没有 MiniCPM5-1B 的预转换权重，这里用参数规模接近的
 * Qwen2.5-1.5B-MNN 做对比，结论只能说明"框架+模型组合"的端到端表现。
 */
object BackendBenchmark {
    private const val TAG = "BackendBenchmark"

    data class Metrics(
        val backend: String,
        val loadMs: Long,
        val ttftMs: Long,
        val totalMs: Long,
        val chars: Int,
        val validJson: Boolean,
        val preview: String
    )

    private val SAMPLE_TRANSCRIPT = """
        喂，您好，这里是阿里云客服中心，我是王帅，工号 WB02455787，请问您现在方便接听电话吗？
        可以，您说。
        好的，我这边看到您最近一直在使用我们的 token plan 服务，想跟您做一个回访，看看使用上有没有遇到什么问题，需不需要我们提供一些支持。
        目前用着还行，主要是在做一些 AI 编程方面的事情。
        明白明白，那您目前主要是用哪个模型呢？千问还是深度求索？
        主要是 DeepSeek 的 V4.1 flash 这个版本。
        好的，了解了。后续我们这边也会更新千问 flash 系列，能力会进一步增强，您有兴趣可以试试。
        行，没问题。
        那这边就先不打扰您了，如果有需要随时拨打 95187 联系我们。
        好的，谢谢，再见。
    """.trimIndent()

    private val SYSTEM_PROMPT = """
        你是通话录音分析器。根据通话信息和转写文本判断这通电话的目的，输出结构化结果。
        只输出一个 JSON 对象，不要 Markdown、不要代码块、不要任何解释文字。
        JSON 字段：intent（一句话，20 字以内）、category（业务领域）、summary（2-3 句）、
        outline（3-5 条要点数组）、actionItems（数组）、sentiment（正面/中性/负面）、urgency（高/中/低）。
        所有内容必须依据转写文本，不得编造。
    """.trimIndent()

    private fun userPrompt(): String = "联系人：阿里云客服\n号码：95187\n转写文本：\n$SAMPLE_TRANSCRIPT\n请输出 JSON："

    private fun availMb(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.availMem / (1024 * 1024)
    }

    private fun validJson(text: String): Boolean {
        val cleaned = text.replace(Regex("```(json)?", RegexOption.IGNORE_CASE), "")
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return false
        return runCatching { org.json.JSONObject(cleaned.substring(start, end + 1)); true }.getOrDefault(false)
    }

    suspend fun run(context: Context, litertModelDir: File, mnnModelDir: File): String =
        withContext(Dispatchers.Default) {
            val lines = StringBuilder()
            lines.appendLine("样本：${SAMPLE_TRANSCRIPT.length} 字中文客服通话转写，输出上限 800 token")
            lines.appendLine("可用内存（前）：${availMb(context)} MB")
            lines.appendLine()

            val litert = runCatching {
                val before = availMb(context)
                val manager = LocalLlmManager(context, litertModelDir)
                val start = System.currentTimeMillis()
                var ttft = 0L
                var first = true
                val out = manager.analyzeCall(SYSTEM_PROMPT, userPrompt(), { _ ->
                    if (first) {
                        first = false
                        ttft = System.currentTimeMillis() - start
                    }
                }, maxOutputTokens = 800)
                val total = System.currentTimeMillis() - start
                manager.release()
                newMetrics("LiteRT-LM (MiniCPM5-1B, GPU)", 0, ttft, total, out, before, availMb(context))
            }.getOrElse {
                Log.e(TAG, "LiteRT 失败", it)
                null
            }

            val mnn4 = runCatching {
                val before = availMb(context)
                val engine = MnnLlm(mnnModelDir.absolutePath, threads = 4)
                val load = engine.load()
                val start = System.currentTimeMillis()
                var ttft = 0L
                var first = true
                val out = engine.generate(SYSTEM_PROMPT, userPrompt(), 800) { _ ->
                    if (first) { first = false; ttft = System.currentTimeMillis() - start }
                }
                val total = System.currentTimeMillis() - start
                engine.close()
                newMetrics("MNN-LLM (Qwen2.5-1.5B, CPU×4)", load, ttft, total, out, before, availMb(context))
            }.getOrElse {
                Log.e(TAG, "MNN x4 失败", it)
                null
            }

            val mnn = runCatching {
                val before = availMb(context)
                val engine = MnnLlm(mnnModelDir.absolutePath, threads = 8)
                val load = engine.load()
                val start = System.currentTimeMillis()
                var ttft = 0L
                var first = true
                val out = engine.generate(SYSTEM_PROMPT, userPrompt(), 800) { _ ->
                    if (first) {
                        first = false
                        ttft = System.currentTimeMillis() - start
                    }
                }
                val total = System.currentTimeMillis() - start
                engine.close()
                newMetrics("MNN-LLM (Qwen2.5-1.5B, CPU×8)", load, ttft, total, out, before, availMb(context))
            }.getOrElse {
                Log.e(TAG, "MNN 失败", it)
                null
            }

            fun append(m: Metrics?) {
                if (m == null) {
                    lines.appendLine("（该后端不可用，见 logcat）")
                    return
                }
                lines.appendLine("【${m.backend}】")
                lines.appendLine("加载 ${m.loadMs}ms · 首字 ${m.ttftMs}ms · 总耗时 ${m.totalMs}ms")
                lines.appendLine("输出 ${m.chars} 字 · JSON ${if (m.validJson) "有效" else "无效"}")
                lines.appendLine("预览：${m.preview.replace("\n", " ")}")
                lines.appendLine()
            }
            append(litert)
            append(mnn)
            append(mnn4)

            val winner = when {
                litert == null && mnn == null -> "都失败"
                litert == null -> "MNN-LLM"
                mnn == null -> "LiteRT-LM"
                litert.validJson && !mnn.validJson -> "LiteRT-LM"
                mnn.validJson && !litert.validJson -> "MNN-LLM"
                litert.totalMs <= mnn.totalMs -> "LiteRT-LM"
                else -> "MNN-LLM"
            }
            lines.appendLine("结论：$winner 更快/更稳（综合耗时与 JSON 有效性）")

            val report = lines.toString()
            Log.i(TAG, "基准结果:\n$report")
            runCatching { File(context.filesDir, "callrec/benchmark.txt").writeText(report) }
            report
        }

    private fun newMetrics(
        name: String, load: Long, ttft: Long, total: Long, out: String, memBefore: Long, memAfter: Long
    ): Metrics {
        val m = Metrics(name, load, ttft, total, out.length, validJson(out), out.take(80))
        Log.i(TAG, "$name: load=$load ttft=$ttft total=$total chars=${m.chars} json=${m.validJson} memΔ=${memBefore - memAfter}MB")
        return m
    }
}