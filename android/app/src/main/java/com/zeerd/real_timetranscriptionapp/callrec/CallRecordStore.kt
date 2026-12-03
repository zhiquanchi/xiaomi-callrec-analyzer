package com.zeerd.real_timetranscriptionapp.callrec

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 分析结果持久化：fileName → CallAnalysisResult。
 *
 * 通话录音动辄几千条，用 Room 有点重；结果本身是「一条录音一份 JSON」，
 * 直接落在应用私有目录里既简单又能随 APK 卸载清理。
 */
class CallRecordStore(context: Context) {
    private val TAG = "CallRecordStore"
    private val file = File(context.filesDir, "callrec/results.json")
    private val cache = ConcurrentHashMap<String, CallAnalysisResult>()

    init {
        load()
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText())
            for (key in root.keys()) {
                val obj = root.optJSONObject(key) ?: continue
                cache[key] = CallAnalysisResult.fromJson(obj)
            }
            Log.i(TAG, "加载历史分析结果 ${cache.size} 条")
        }.onFailure { Log.e(TAG, "读取分析结果失败: ${it.message}", it) }
    }

    fun get(fileName: String): CallAnalysisResult? = cache[fileName]

    fun all(): Map<String, CallAnalysisResult> = cache.toMap()

    fun put(fileName: String, result: CallAnalysisResult) {
        cache[fileName] = result
        saveAsync()
    }

    fun remove(fileName: String) {
        cache.remove(fileName)
        saveAsync()
    }

    private var saving = false

    @Synchronized
    private fun saveAsync() {
        if (saving) return
        saving = true
        Thread {
            try {
                // 给批量分析留出合并写入的窗口，避免每条都整表落盘
                Thread.sleep(1500)
                saveNow()
            } catch (e: Exception) {
                Log.e(TAG, "保存分析结果失败: ${e.message}", e)
            } finally {
                synchronized(this) { saving = false }
            }
        }.start()
    }

    @Synchronized
    fun saveNow() {
        runCatching {
            file.parentFile?.mkdirs()
            val root = JSONObject()
            cache.forEach { (key, value) -> root.put(key, value.toJson()) }
            val tmp = File(file.parentFile, "results.json.tmp")
            tmp.writeText(root.toString())
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        }.onFailure { Log.e(TAG, "写入分析结果失败: ${it.message}", it) }
    }
}