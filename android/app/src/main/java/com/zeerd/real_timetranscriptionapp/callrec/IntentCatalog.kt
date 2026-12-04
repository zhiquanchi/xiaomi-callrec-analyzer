package com.zeerd.real_timetranscriptionapp.callrec

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * 自维护的「意图表」。
 *
 * 传统做法是给模型一个固定枚举；这里反过来：由模型自己决定意图措辞，
 * 每次分析后把意图记入这张表（相同措辞归并计数）。下次分析时把常用的
 * 意图作为"可复用词汇"放进提示词，模型可以复用，也可以继续新增。
 *
 * 好处：不受预设分类限制，长尾意图（比如"确认退款进度""协调改期"）会自己长出来；
 * 相同意图说法趋于统一，便于筛选和统计。
 */
class IntentCatalog(context: Context) {
    data class Entry(val intent: String, val count: Int, val lastUsedMs: Long)

    private val tag = "IntentCatalog"
    private val file = File(context.filesDir, "callrec/intents.json")
    private val entries = LinkedHashMap<String, Entry>() // key = 归一化后的意图

    init {
        load()
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText())
            for (key in root.keys()) {
                val o = root.optJSONObject(key) ?: continue
                entries[key] = Entry(
                    intent = o.optString("intent", key),
                    count = o.optInt("count", 1),
                    lastUsedMs = o.optLong("lastUsedMs")
                )
            }
            Log.i(tag, "加载意图表 ${entries.size} 条")
        }.onFailure { Log.w(tag, "读取意图表失败: ${it.message}") }
    }

    /** 最常用的 [limit] 条意图，供提示词复用。 */
    @Synchronized
    fun top(limit: Int = 20): List<Entry> =
        entries.values.sortedWith(compareByDescending<Entry> { it.count }.thenByDescending { it.lastUsedMs })
            .take(limit)

    /** 记录一次分析结果；相同（归一化后）意图只累加计数。 */
    @Synchronized
    fun record(intent: String) {
        val cleaned = intent.trim().trim('。', '，', ',', '.', '"', '“', '”')
        if (cleaned.length < 2) return
        val key = normalize(cleaned)
        val prev = entries[key]
        entries[key] = if (prev == null) {
            Entry(cleaned, 1, System.currentTimeMillis())
        } else {
            prev.copy(count = prev.count + 1, lastUsedMs = System.currentTimeMillis())
        }
        saveAsync()
    }

    @Synchronized
    fun size(): Int = entries.size

    private fun normalize(s: String): String =
        s.replace(Regex("[\\s，。！？；：、,.!?;:\"'“”‘’（）()\\[\\]【】]"), "").lowercase()

    @Volatile
    private var saving = false

    private fun saveAsync() {
        if (saving) return
        saving = true
        Thread {
            try {
                Thread.sleep(800)
                saveNow()
            } finally {
                saving = false
            }
        }.start()
    }

    @Synchronized
    fun saveNow() {
        runCatching {
            file.parentFile?.mkdirs()
            val root = JSONObject()
            entries.forEach { (key, e) ->
                root.put(key, JSONObject().apply {
                    put("intent", e.intent)
                    put("count", e.count)
                    put("lastUsedMs", e.lastUsedMs)
                })
            }
            val tmp = File(file.parentFile, "intents.json.tmp")
            tmp.writeText(root.toString())
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        }.onFailure { Log.w(tag, "保存意图表失败: ${it.message}") }
    }
}