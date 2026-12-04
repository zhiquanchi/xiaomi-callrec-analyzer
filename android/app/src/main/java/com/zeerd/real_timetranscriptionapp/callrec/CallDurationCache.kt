package com.zeerd.real_timetranscriptionapp.callrec

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 录音时长缓存。
 *
 * 冷启动慢的根因是给 2500+ 个 mp3 逐个 `MediaMetadataRetriever` 读时长（十几秒）。
 * 时长只跟「文件大小 + 修改时间」有关，因此把它们缓存到磁盘：
 * 下次启动直接用缓存渲染列表，只有新增/变更的文件才去读时长，且可以后台慢慢补。
 */
class CallDurationCache(context: Context) {
    private data class Entry(val size: Long, val mtime: Long, val durationMs: Long)

    private val tag = "CallDurationCache"
    private val file = File(context.filesDir, "callrec/durations.json")
    private val map = ConcurrentHashMap<String, Entry>()
    private var dirty = false

    init {
        load()
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText())
            for (key in root.keys()) {
                val e = root.optJSONObject(key) ?: continue
                map[key] = Entry(
                    size = e.optLong("size"),
                    mtime = e.optLong("mtime"),
                    durationMs = e.optLong("duration")
                )
            }
            Log.i(tag, "加载时长缓存 ${map.size} 条")
        }.onFailure { Log.w(tag, "读取时长缓存失败: ${it.message}") }
    }

    /** 命中且文件未变更时返回时长，否则 null。 */
    fun get(fileName: String, size: Long, mtime: Long): Long? {
        val e = map[fileName] ?: return null
        return if (e.size == size && e.mtime == mtime) e.durationMs else null
    }

    fun put(fileName: String, size: Long, mtime: Long, durationMs: Long) {
        map[fileName] = Entry(size, mtime, durationMs)
        dirty = true
    }

    fun remove(fileName: String) {
        if (map.remove(fileName) != null) dirty = true
    }

    fun saveQuietly() = runCatching { save() }

    /** 清理已经不存在的文件，避免缓存无限增长。 */
    fun retain(names: Set<String>) {
        val stale = map.keys.filter { it !in names }
        if (stale.isNotEmpty()) {
            stale.forEach { map.remove(it) }
            dirty = true
        }
    }

    @Synchronized
    fun save() {
        if (!dirty) return
        runCatching {
            file.parentFile?.mkdirs()
            val root = JSONObject()
            map.forEach { (key, e) ->
                root.put(key, JSONObject().apply {
                    put("size", e.size)
                    put("mtime", e.mtime)
                    put("duration", e.durationMs)
                })
            }
            val tmp = File(file.parentFile, "durations.json.tmp")
            tmp.writeText(root.toString())
            if (file.exists()) file.delete()
            tmp.renameTo(file)
            dirty = false
        }.onFailure { Log.w(tag, "保存时长缓存失败: ${it.message}") }
    }
}