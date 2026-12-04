package com.zeerd.real_timetranscriptionapp.callrec

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File

/**
 * 芯片架构探测 + 运行方案（跑哪个模型、用哪个后端、开多少线程）。
 *
 * 不依赖任何私有 API：SoC/ABI 来自 Build + ro.soc.*，内存来自 ActivityManager，
 * GPU/NPU 通过系统库与 GLES 版本推断，CPU 簇通过 sysfs 频率表聚类。
 */
object ChipProbe {
    private const val TAG = "ChipProbe"

    data class CpuCluster(val cores: Int, val maxFreqMhz: Int)
    data class NpuInfo(val vendor: String, val runtime: String, val available: Boolean)

    data class DeviceProfile(
        val socModel: String,
        val socManufacturer: String,
        val hardware: String,
        val abi: String,
        val cores: Int,
        val clusters: List<CpuCluster>,
        val bigCores: Int,
        val glesVersion: String,
        val openCl: Boolean,
        val vulkan: Boolean,
        val npu: NpuInfo,
        val totalMemMb: Long,
        val availMemMb: Long
    )

    /** 运行方案：给 UI 展示、给控制器执行。 */
    data class Plan(
        val modelTier: String,       // 建议模型规模
        val backend: String,         // CPU / GPU(OpenCL) / NPU
        val threads: Int,
        val reasons: List<String>
    )

    fun probe(context: Context): DeviceProfile {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }

        val clusters = readCpuClusters()
        val maxFreq = clusters.maxOfOrNull { it.maxFreqMhz } ?: 0
        val bigCores = clusters.filter { it.maxFreqMhz >= maxFreq * 0.85 }.sumOf { it.cores }

        val gles = runCatching { am.deviceConfigurationInfo.glEsVersion }.getOrDefault("unknown")
        val openCl = runCatching { System.loadLibrary("OpenCL"); true }.getOrDefault(false) ||
            File("/vendor/lib64/libOpenCL.so").exists() || File("/vendor/lib/libOpenCL.so").exists()
        val vulkan = context.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION) ||
            File("/vendor/lib64/libvulkan.so").exists()

        return DeviceProfile(
            socModel = Build.SOC_MODEL.ifBlank { sysProp("ro.soc.model") }.ifBlank { "unknown" },
            socManufacturer = Build.SOC_MANUFACTURER.ifBlank { sysProp("ro.soc.manufacturer") }.ifBlank { "unknown" },
            hardware = Build.HARDWARE,
            abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
            cores = Runtime.getRuntime().availableProcessors(),
            clusters = clusters,
            bigCores = bigCores.coerceAtLeast(1),
            glesVersion = gles,
            openCl = openCl,
            vulkan = vulkan,
            npu = probeNpu(),
            totalMemMb = mi.totalMem / (1024 * 1024),
            availMemMb = mi.availMem / (1024 * 1024)
        )
    }

    /** 给出「跑什么模型、用什么后端、开几线程」的方案。 */
    fun plan(p: DeviceProfile): Plan {
        val reasons = mutableListOf<String>()

        // 1) 模型规模：可用内存决定
        val budget = minOf((p.availMemMb * 0.65).toLong(), (p.totalMemMb * 0.45).toLong())
        val modelTier = when {
            budget >= 3200 -> "3B–4B (int4)"
            budget >= 1700 -> "2B (int4)"
            budget >= 900 -> "1B–1.5B (int4)"
            else -> "0.5B 或规则模式"
        }
        reasons += "可用内存 ${p.availMemMb}MB / 预算 ${budget}MB → $modelTier"

        // 2) 后端：NPU > GPU(新旗舰) > CPU
        val isRecentFlagship = p.socModel.contains("8850", true) || p.hardware.contains("canoe", true) ||
            p.totalMemMb >= 12000
        val backend = when {
            p.npu.available && p.npu.runtime.contains("QNN") -> "NPU (QNN)"
            p.openCl && isRecentFlagship -> "GPU (OpenCL)"
            else -> "CPU"
        }
        reasons += when {
            backend.startsWith("NPU") -> "检测到 ${p.npu.vendor} + QNN 运行时，优先 NPU"
            backend.startsWith("GPU") -> "OpenCL 可用且为新一代旗舰（${p.socModel}），GPU 更快"
            else -> "GPU/NPU 收益有限（${p.socModel}，OpenCL=${p.openCl}），CPU 更稳"
        }

        // 3) 线程：性能核数量，最多 8
        val threads = p.bigCores.coerceIn(4, 8)
        reasons += "性能核 ${p.bigCores} 个（共 ${p.cores} 核） → ${threads} 线程"

        return Plan(modelTier, backend, threads, reasons)
    }

    fun summary(p: DeviceProfile): String = buildString {
        appendLine("SoC: ${p.socManufacturer} ${p.socModel}（${p.hardware}）")
        appendLine("CPU: ${p.cores} 核 · " + p.clusters.joinToString(" / ") { "${it.cores}×${it.maxFreqMhz}MHz" })
        appendLine("GPU: GLES ${p.glesVersion} · OpenCL=${if (p.openCl) "有" else "无"} · Vulkan=${if (p.vulkan) "有" else "无"}")
        append("NPU: ${p.npu.vendor} · 运行时=${p.npu.runtime} · ${if (p.npu.available) "可用" else "不可用"}")
    }.trim()

    private fun probeNpu(): NpuInfo {
        val vendor = Build.SOC_MANUFACTURER.ifBlank { sysProp("ro.soc.manufacturer") }
        val qnn = listOf("/vendor/lib64/libQnnHtp.so", "/vendor/lib64/libQnnHtpV73Skel.so", "/vendor/lib64/libQnnSystem.so")
            .any { File(it).exists() }
        val snpe = File("/vendor/lib64/libSNPE.so").exists()
        val hexagon = File("/vendor/lib64/libcdsprpc.so").exists() || File("/vendor/lib/aDSP").exists()
        val runtime = when {
            qnn -> "QNN"
            snpe -> "SNPE(旧)"
            hexagon -> "Hexagon DSP"
            else -> "无"
        }
        return NpuInfo(vendor.ifBlank { "unknown" }, runtime, qnn || snpe || hexagon)
    }

    private fun readCpuClusters(): List<CpuCluster> {
        val freqByCpu = ArrayList<Int>()
        var i = 0
        while (i < 32) {
            val f = File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
            if (!f.exists()) break
            freqByCpu.add((f.readText().trim().toLongOrNull() ?: 0L).div(1000).toInt())
            i++
        }
        if (freqByCpu.isEmpty()) {
            return listOf(CpuCluster(Runtime.getRuntime().availableProcessors(), 0))
        }
        return freqByCpu.groupingBy { it }.eachCount()
            .map { (freq, count) -> CpuCluster(count, freq) }
            .sortedBy { it.maxFreqMhz }
    }

    private fun sysProp(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        cls.getMethod("get", String::class.java).invoke(null, key) as? String ?: ""
    }.getOrDefault("")
}