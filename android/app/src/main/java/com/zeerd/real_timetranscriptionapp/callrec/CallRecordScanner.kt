package com.zeerd.real_timetranscriptionapp.callrec

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Environment
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * 扫描小米系统录音机目录下的通话录音。
 *
 * 实测路径（Xiaomi 17 Pro Max / HyperOS 4.0）：
 *   /storage/emulated/0/MIUI/sound_recorder/call_rec/
 * 文件名格式：
 *   联系人(13900000000)_20241015154445.mp3
 *   美团(950133)_20240109121331.mp3
 *   18500000000_20210204135014.mp3          （无括号的早期格式）
 *
 * 目录属主是 MediaProvider（uid 10260），普通应用需要「所有文件访问」权限才能用 File API 直读。
 */
class CallRecordScanner(private val context: Context) {

    companion object {
        private const val TAG = "CallRecordScanner"
        const val RELATIVE_DIR = "MIUI/sound_recorder/call_rec"

        // 联系人(号码)_yyyyMMddHHmmss.mp3
        private val WITH_NUMBER = Regex("""^(.+?)\(([^()]*)\)_(\d{14})\.mp3$""", RegexOption.IGNORE_CASE)
        // 号码_yyyyMMddHHmmss.mp3
        private val PLAIN = Regex("""^([^()_]+)_(\d{14})\.mp3$""", RegexOption.IGNORE_CASE)

        /**
         * 是否有「所有文件访问」权限（Android 11+ 的 MANAGE_EXTERNAL_STORAGE）。
         * 没有它，File 直读 /storage/emulated/0/MIUI/... 会抛 SecurityException。
         */
        fun hasAllFilesAccess(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Environment.isExternalStorageManager()
            } else {
                true
            }
        }

        fun recordingsDir(): File = File(Environment.getExternalStorageDirectory(), RELATIVE_DIR)

        fun defaultDirCandidates(): List<File> = listOf(
            recordingsDir(),
            File("/storage/emulated/0/$RELATIVE_DIR"),
            File("/sdcard/$RELATIVE_DIR")
        )
    }

    /** 解析文件名，返回 (联系人名, 号码, 开始时间毫秒)。解析失败返回 null。 */
    fun parseFileName(name: String): Triple<String, String, Long>? {
        val withNumber = WITH_NUMBER.matchEntire(name)
        if (withNumber != null) {
            val contact = withNumber.groupValues[1].trim()
            val number = withNumber.groupValues[2].trim()
            val ts = parseTimestamp(withNumber.groupValues[3]) ?: return null
            // 名字和号码完全一致时视为没有存联系人
            val realContact = if (contact == number) "" else contact
            return Triple(realContact, number, ts)
        }
        val plain = PLAIN.matchEntire(name)
        if (plain != null) {
            val ts = parseTimestamp(plain.groupValues[2]) ?: return null
            return Triple("", plain.groupValues[1].trim(), ts)
        }
        return null
    }

    private fun parseTimestamp(raw: String): Long? = runCatching {
        val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
        fmt.isLenient = false
        fmt.parse(raw)?.time
    }.getOrNull()

    data class ScanResult(
        val records: List<CallRecord>,
        val dir: File?,
        val error: String? = null
    )

    data class DirListing(val dir: File?, val files: List<File>, val error: String?)

    /** 只列文件，不读时长：2500 个文件约几十毫秒，冷启动先用它把列表画出来。 */
    fun listAudioFiles(): DirListing {
        if (!hasAllFilesAccess(context)) {
            return DirListing(recordingsDir(), emptyList(), "缺少「所有文件访问」权限")
        }
        val dir = defaultDirCandidates().firstOrNull { it.isDirectory }
            ?: return DirListing(null, emptyList(), "未找到通话录音目录 $RELATIVE_DIR")
        val files = runCatching { dir.listFiles { f -> f.isFile && f.name.endsWith(".mp3", true) } }
            .getOrNull()?.toList().orEmpty()
        return DirListing(dir, files, if (files.isEmpty()) "目录为空或无法读取" else null)
    }

    /** 用已知时长组装一条记录；文件名解析失败返回 null。 */
    fun buildRecord(file: File, durationMs: Long): CallRecord? {
        val (contact, number, ts) = parseFileName(file.name) ?: return null
        return CallRecord(
            fileName = file.name,
            filePath = file.absolutePath,
            contactName = contact,
            phoneNumber = number,
            startTimeMs = ts,
            sizeBytes = file.length(),
            durationMs = durationMs
        )
    }

    /**
     * 扫描目录并组装 [CallRecord] 列表（按时间倒序）。
     * @param durationReader 是否读取每条录音时长（2598 条约需十几秒，可关闭以加快列表加载）
     */
    fun scan(durationReader: Boolean = true, limit: Int = Int.MAX_VALUE): ScanResult {
        if (!hasAllFilesAccess(context)) {
            return ScanResult(emptyList(), recordingsDir(), "缺少「所有文件访问」权限")
        }
        val dir = defaultDirCandidates().firstOrNull { it.isDirectory }
            ?: return ScanResult(emptyList(), null, "未找到通话录音目录 ${RELATIVE_DIR}")

        val files = runCatching { dir.listFiles { f -> f.isFile && f.name.endsWith(".mp3", true) } }
            .getOrNull()?.toList().orEmpty()
        if (files.isEmpty()) {
            return ScanResult(emptyList(), dir, "目录为空或无法读取")
        }

        val records = ArrayList<CallRecord>(minOf(files.size, limit))
        for (file in files) {
            val parsed = parseFileName(file.name) ?: continue
            val (contact, number, ts) = parsed
            val duration = if (durationReader) readDurationMs(file) else 0L
            records.add(
                CallRecord(
                    fileName = file.name,
                    filePath = file.absolutePath,
                    contactName = contact,
                    phoneNumber = number,
                    startTimeMs = ts,
                    sizeBytes = file.length(),
                    durationMs = duration
                )
            )
        }
        records.sortByDescending { it.startTimeMs }
        Log.i(TAG, "扫描完成：${records.size} 条，目录=${dir.absolutePath}")
        return ScanResult(if (records.size > limit) records.subList(0, limit) else records, dir)
    }

    fun readDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }
}