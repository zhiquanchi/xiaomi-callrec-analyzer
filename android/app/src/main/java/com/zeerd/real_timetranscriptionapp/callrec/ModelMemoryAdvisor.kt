package com.zeerd.real_timetranscriptionapp.callrec

import android.app.ActivityManager
import android.content.Context
import android.util.Log

/**
 * 设备内存探测 + 模型选型建议。
 *
 * 参考主流端侧框架（PocketPal / Google AI Edge Gallery / Off Grid AI）的做法：
 * 不直接按机型猜，而是读系统实际可用内存，再按「4-bit 量化下 1B≈0.8–1GB、
 * 3B≈2–3GB、7B≈4–5GB」的经验值给出推荐，并在模型过大时提示。
 */
object ModelMemoryAdvisor {
    private const val TAG = "ModelMemoryAdvisor"

    data class DeviceMemory(
        val totalMb: Long,
        val availMb: Long,
        val thresholdMb: Long,
        val lowMemory: Boolean,
        val isLowRamDevice: Boolean,
        val largeHeapMb: Long
    )

    data class Recommendation(
        val title: String,
        val maxParamsLabel: String,
        val budgetMb: Long,
        val detail: String
    )

    fun read(context: Context): DeviceMemory {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return DeviceMemory(
            totalMb = info.totalMem / (1024 * 1024),
            availMb = info.availMem / (1024 * 1024),
            thresholdMb = info.threshold / (1024 * 1024),
            lowMemory = info.lowMemory,
            isLowRamDevice = am.isLowRamDevice,
            largeHeapMb = am.largeMemoryClass.toLong()
        )
    }

    /**
     * 预算取「可用内存的 65%」和「总内存的 45%」里的较小值：
     * 前者防止高估（系统还要留给相机/输入法），后者兜住“刚开机可用很多”的假象。
     */
    fun recommend(mem: DeviceMemory): Recommendation {
        val budget = minOf((mem.availMb * 0.65).toLong(), (mem.totalMb * 0.45).toLong())
        val (title, params, detail) = when {
            budget >= 3200 -> Triple(
                "推荐 3B～4B（int4）",
                "≤4B",
                "内存充足，可以用 3B/4B 模型，意图和大纲质量明显更好；速度约为 1B 的 1/3～1/4。"
            )
            budget >= 1700 -> Triple(
                "推荐 2B（int4）",
                "≤2B",
                "可以稳定跑 2B int4，质量和速度比较平衡；4B 会比较吃紧，容易被系统回收。"
            )
            budget >= 900 -> Triple(
                "推荐 1B（int4）",
                "≤1B",
                "当前可用内存适合 1B int4（约 0.8GB）；2B 可以尝试但不稳定。"
            )
            else -> Triple(
                "内存偏紧：建议 0.5B 或规则模式",
                "≤0.5B",
                "可用内存不足 1GB，加载 LLM 容易被系统杀掉；建议用规则分类，或分析前先清理后台。"
            )
        }
        Log.i(TAG, "内存 total=${mem.totalMb}MB avail=${mem.availMb}MB budget=${budget}MB → $title")
        return Recommendation(title, params, budget, detail)
    }

    /** 模型体积相对于预算是否偏大；偏大时返回给用户的提示，否则 null。 */
    fun warningFor(mem: DeviceMemory, modelSizeMb: Long): String? {
        val budget = minOf((mem.availMb * 0.65).toLong(), (mem.totalMb * 0.45).toLong())
        if (modelSizeMb <= 0) return null
        if (mem.lowMemory) return "系统处于低内存状态，建议先清理后台再分析"
        if (modelSizeMb > budget) {
            return "当前模型约 ${modelSizeMb}MB，超过可用预算 ${budget}MB，可能被系统回收或很慢"
        }
        return null
    }

    fun summary(mem: DeviceMemory): String =
        "总内存 ${fmt(mem.totalMb)} / 可用 ${fmt(mem.availMb)}"

    private fun fmt(mb: Long): String =
        if (mb >= 1024) String.format("%.1f GB", mb / 1024f) else "${mb} MB"
}