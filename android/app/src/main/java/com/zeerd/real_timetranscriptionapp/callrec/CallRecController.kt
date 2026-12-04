package com.zeerd.real_timetranscriptionapp.callrec

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.zeerd.real_timetranscriptionapp.LocalLlmManager
import com.zeerd.real_timetranscriptionapp.ModelManager
import com.zeerd.real_timetranscriptionapp.SileroVadWrapper
import com.zeerd.real_timetranscriptionapp.WhisperWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 通话录音分析模块的单一状态源（不引入 ViewModel 依赖，跟随现有
 * TranscriptionState 的单例风格，Activity/Service 都能共享）。
 */
object CallRecController {
    private const val TAG = "CallRecController"

    private lateinit var appContext: Context
    private lateinit var modelManager: ModelManager
    private lateinit var store: CallRecordStore
    private lateinit var durationCache: CallDurationCache
    private lateinit var intentCatalog: IntentCatalog
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _records = MutableStateFlow<List<CallRecord>>(emptyList())
    val records = _records.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()

    private val _hasPermission = MutableStateFlow(false)
    val hasPermission = _hasPermission.asStateFlow()

    private val _scanMessage = MutableStateFlow<String?>(null)
    val scanMessage = _scanMessage.asStateFlow()

    private val _dirPath = MutableStateFlow("")
    val dirPath = _dirPath.asStateFlow()

    // 批量分析进度
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()
    private val _progressText = MutableStateFlow<String?>(null)
    val progressText = _progressText.asStateFlow()
    private val _progressFraction = MutableStateFlow(0f)
    val progressFraction = _progressFraction.asStateFlow()

    private var job: Job? = null
    private var quickJob: Job? = null
    private var lastQuickAt = 0L
    private var lastQuickLen = 0
    // 引擎闲置释放：分析结束后不立刻卸载，2 分钟内再次分析可直接复用，超时再真正 close
    private var idleReleaseJob: Job? = null
    private var vad: SileroVadWrapper? = null
    private var asr: WhisperWrapper? = null
    private var llm: LocalLlmManager? = null
    private var mnnLlm: MnnLlm? = null
    private var remoteLlm: RemoteLlmClient? = null
    private var analyzer: CallAnalyzer? = null

    fun init(context: Context, models: ModelManager) {
        appContext = context.applicationContext
        modelManager = models
        store = CallRecordStore(appContext)
        durationCache = CallDurationCache(appContext)
        intentCatalog = IntentCatalog(appContext)
        _hasPermission.value = CallRecordScanner.hasAllFilesAccess(appContext)
    }

    fun refreshPermission() {
        _hasPermission.value = CallRecordScanner.hasAllFilesAccess(appContext)
    }

    /**
     * 两段式加载：
     * 1) 只列目录 + 读时长缓存，几十毫秒内先把列表画出来；
     * 2) 后台给新增/变更的文件补时长，分批刷进 UI 并写回缓存。
     *
     * 之前一次性对 2500+ 文件跑 MediaMetadataRetriever，冷启动要等十几秒。
     */
    fun refresh(limit: Int = Int.MAX_VALUE) {
        if (_loading.value) return
        _loading.value = true
        scope.launch {
            val scanner = CallRecordScanner(appContext)
            val listing = withContext(Dispatchers.IO) { scanner.listAudioFiles() }
            _dirPath.value = listing.dir?.absolutePath ?: CallRecordScanner.RELATIVE_DIR
            _scanMessage.value = listing.error
            _hasPermission.value = CallRecordScanner.hasAllFilesAccess(appContext)

            if (listing.files.isEmpty()) {
                _records.value = emptyList()
                _loading.value = false
                return@launch
            }

            // 第一段：用缓存时长立刻出列表
            var missing = 0
            val quick = ArrayList<CallRecord>(listing.files.size)
            withContext(Dispatchers.IO) {
                for (file in listing.files) {
                    val cached = durationCache.get(file.name, file.length(), file.lastModified())
                    if (cached == null) missing++
                    val record = scanner.buildRecord(file, cached ?: 0L) ?: continue
                    val saved = store.get(record.fileName)
                    quick.add(
                        if (saved != null) record.copy(checkState = AnalysisState.DONE, result = saved)
                        else record
                    )
                }
            }
            quick.sortByDescending { it.startTimeMs }
            durationCache.retain(quick.map { it.fileName }.toSet())
            _records.value = if (quick.size > limit) quick.subList(0, limit) else quick
            _loading.value = false
            Log.i(TAG, "首屏 ${quick.size} 条，待补时长 $missing 条")

            if (missing > 0) {
                // 第二段：后台并发补时长（MediaMetadataRetriever 是 IO 密集，4 路并发约快 3~4 倍）
                val todo = quick.filter { it.durationMs == 0L && File(it.filePath).exists() }
                val fresh = HashMap<String, Long>()
                withContext(Dispatchers.IO) {
                    todo.chunked(64).forEach { chunk ->
                        val results = coroutineScope {
                            chunk.map { record ->
                                async {
                                    val file = File(record.filePath)
                                    val duration = scanner.readDurationMs(file)
                                    durationCache.put(file.name, file.length(), file.lastModified(), duration)
                                    file.name to duration
                                }
                            }.awaitAll()
                        }
                        results.forEach { (name, duration) -> fresh[name] = duration }
                        publishDurations(fresh)
                        durationCache.saveQuietly()
                    }
                    Log.i(TAG, "补时长完成 ${fresh.size} 条")
                }
            }
        }
    }

    private suspend fun publishDurations(fresh: Map<String, Long>) = withContext(Dispatchers.Main) {
        _records.value = _records.value.map { r ->
            val d = fresh[r.fileName]
            if (d != null && d > 0 && r.durationMs != d) r.copy(durationMs = d) else r
        }
    }

    private fun ensureAnalyzer(): CallAnalyzer? {
        analyzer?.let { return it }
        val asrModelId = modelManager.getSelectedModelId()
        if (asrModelId.isEmpty()) {
            _scanMessage.value = "没有可用的语音识别模型，请到设置页下载（推荐 SenseVoice Small）"
            return null
        }
        // 远程大模型优先：开启后不再加载 0.8GB 本地模型，ASR 仍在本地跑。
        val remoteConfig = RemoteLlmStore.load(appContext)
        if (remoteConfig.isReady) {
            val remote = RemoteLlmClient(remoteConfig)
            val newVad = SileroVadWrapper(appContext)
            val newAsr = WhisperWrapper(appContext, asrModelId, modelManager.getModelDir(asrModelId))
            vad = newVad
            asr = newAsr
            llm = null
            mnnLlm = null
            remoteLlm = remote
            // 边转写边猜意图不走向远程：每 1.2 秒一次请求既慢又费额度，本地模型缺省时就不显示初步判断。
            analyzer = CallAnalyzer(
                transcriber = CallTranscriber(newVad, newAsr),
                llmInvoker = CallAnalyzer.LlmInvoker { system, prompt -> remote.complete(system, prompt) },
                intentCatalog = intentCatalog,
                quickInvoker = null,
                llmSource = "remote"
            )
            Log.i(TAG, "分析后端：远程模型 ${remoteConfig.model} @ ${remoteConfig.baseUrl}")
            return analyzer
        }

        // 芯片探测 → 决定用哪个后端、几线程（NPU/GPU/CPU）
        val profile = ChipProbe.probe(appContext)
        val plan = ChipProbe.plan(profile)
        val mnnBackend = when {
            plan.backend.startsWith("GPU") &&
                File(appContext.applicationInfo.nativeLibraryDir, "libMNN_CL.so").exists() -> "opencl"
            else -> "cpu"
        }
        Log.i(
            TAG,
            "芯片方案：${profile.socModel} · ${plan.modelTier} · ${plan.backend} · " +
                "${plan.threads} 线程（实际后端=$mnnBackend）"
        )

        // 优先 MNN-LLM（Qwen2.5-1.5B）：实测 JSON 成功率与速度都优于 LiteRT+MiniCPM5-1B
        val mnnDir = File(appContext.filesDir, "models/mnn-qwen")
        val mnnInvoker = if (File(mnnDir, "config.json").exists() && File(mnnDir, "llm.mnn.weight").exists()) {
            val engine = MnnLlm(mnnDir.absolutePath, threads = plan.threads, backend = mnnBackend)
            val loadMs = engine.load()
            if (loadMs > 0 && engine.isReady()) {
                mnnLlm = engine
                CallAnalyzer.LlmInvoker { system, prompt -> engine.generate(system, prompt, 800) }
            } else {
                runCatching { engine.close() }
                null
            }
        } else null

        val llmModelId = modelManager.getSelectedLlmModelId()
        val llmReady = llmModelId.isNotEmpty() && modelManager.isModelReady(llmModelId)

        val newVad = SileroVadWrapper(appContext)
        val newAsr = WhisperWrapper(appContext, asrModelId, modelManager.getModelDir(asrModelId))
        val newLlm = if (mnnInvoker == null && llmReady) {
            LocalLlmManager(appContext, modelManager.getModelDir(llmModelId))
        } else null
        val invoker = mnnInvoker ?: newLlm?.let { manager ->
            CallAnalyzer.LlmInvoker { system, prompt -> manager.analyzeCall(system, prompt) }
        }
        // 边转写边判意图用的轻量调用器（输出限制几十个 token，避免拖慢 ASR）
        val quickInvoker = when {
            mnnLlm != null -> CallAnalyzer.LlmInvoker { system, prompt ->
                mnnLlm?.generate(system, prompt, maxTokens = 48) ?: ""
            }
            newLlm != null -> CallAnalyzer.LlmInvoker { system, prompt ->
                newLlm.analyzeCall(system, prompt, maxOutputTokens = 48)
            }
            else -> null
        }
        vad = newVad
        asr = newAsr
        llm = newLlm
        analyzer = CallAnalyzer(CallTranscriber(newVad, newAsr), invoker, intentCatalog, quickInvoker)
        return analyzer
    }

    /** 分析单条 */
    fun analyzeOne(record: CallRecord) = analyzeList(listOf(record))

    /** 批量分析（顺序执行，避免同时跑多个 ASR/LLM 实例把内存打爆） */
    fun analyzeList(targets: List<CallRecord>) {
        if (_running.value || targets.isEmpty()) return
        idleReleaseJob?.cancel()
        _running.value = true
        job = scope.launch {
            try {
                val engine = ensureAnalyzer() ?: return@launch
                var done = 0
                for (record in targets) {
                    if (!isActive) break
                    updateRecord(record.fileName) {
                        it.copy(
                            checkState = AnalysisState.RUNNING,
                            errorMessage = null,
                            partialTranscript = "",
                            partialIntent = ""
                        )
                    }
                    lastQuickAt = 0L
                    lastQuickLen = 0
                    _progressText.value = "(${done + 1}/${targets.size}) ${record.displayTitle}"
                    val result = runCatching {
                        engine.analyze(
                            record,
                            onProgress = { p ->
                                _progressText.value = "(${done + 1}/${targets.size}) ${record.displayTitle} · ${p.stage}"
                                _progressFraction.value = (done + p.fraction) / targets.size
                            },
                            onPartialTranscript = { text ->
                                updateRecord(record.fileName) { it.copy(partialTranscript = text) }
                                // 每 +60 字且距上次 ≥1.2s 才猜一次意图，避免和 ASR 抢 CPU
                                val now = System.currentTimeMillis()
                                if (text.length - lastQuickLen >= 60 &&
                                    now - lastQuickAt >= 1200 &&
                                    quickJob?.isActive != true
                                ) {
                                    lastQuickAt = now
                                    lastQuickLen = text.length
                                    quickJob = scope.launch {
                                        val guess = runCatching { engine.quickIntent(text) }.getOrNull()
                                        if (guess != null) {
                                            updateRecord(record.fileName) { it.copy(partialIntent = guess) }
                                        }
                                    }
                                }
                            }
                        )
                    }
                    quickJob?.cancel()
                    if (!isActive) {
                        // 用户中途删除/取消：不要落结果
                        updateRecord(record.fileName) {
                            it.copy(partialTranscript = "", partialIntent = "")
                        }
                        break
                    }
                    result.onSuccess { analysis ->
                        store.put(record.fileName, analysis)
                        updateRecord(record.fileName) {
                            it.copy(
                                checkState = AnalysisState.DONE,
                                result = analysis,
                                partialTranscript = "",
                                partialIntent = ""
                            )
                        }
                    }.onFailure { e ->
                        Log.e(TAG, "分析失败 ${record.fileName}", e)
                        updateRecord(record.fileName) {
                            it.copy(checkState = AnalysisState.FAILED, errorMessage = e.message ?: "未知错误")
                        }
                    }
                    done++
                    _progressFraction.value = done.toFloat() / targets.size
                }
            } finally {
                _progressText.value = null
                _progressFraction.value = 0f
                _running.value = false
                scheduleIdleRelease()
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        _running.value = false
        _progressText.value = null
    }

    /** 分析结束后延迟释放，避免下一条分析又要重新加载 0.8GB 模型。 */
    private fun scheduleIdleRelease() {
        idleReleaseJob?.cancel()
        idleReleaseJob = scope.launch {
            delay(120_000)
            releaseEngines()
            Log.i(TAG, "引擎闲置 2 分钟，已释放")
        }
    }

    /** 系统内存紧张时立即释放（由 Application.onTrimMemory 调用）。 */
    fun releaseNow() {
        idleReleaseJob?.cancel()
        idleReleaseJob = null
        releaseEngines()
        Log.i(TAG, "收到内存回收信号，已立即释放引擎")
    }

    /** 设置页改完远程/本地 LLM 配置后调用：丢弃当前引擎，下次分析按新配置重建。 */
    fun invalidateEngines() {
        if (_running.value) {
            Log.i(TAG, "分析进行中，配置改动将在本次结束后生效")
            return
        }
        idleReleaseJob?.cancel()
        idleReleaseJob = null
        releaseEngines()
        Log.i(TAG, "配置已变更，已释放引擎以便重建")
    }

    @Synchronized
    private fun releaseEngines() {
        runCatching { asr?.close() }
        runCatching { llm?.release() }
        runCatching { mnnLlm?.close() }
        runCatching { remoteLlm?.close() }
        asr = null
        llm = null
        mnnLlm = null
        remoteLlm = null
        vad = null
        analyzer = null
    }

    private fun updateRecord(fileName: String, transform: (CallRecord) -> CallRecord) {
        _records.value = _records.value.map { if (it.fileName == fileName) transform(it) else it }
    }

    /**
     * 删除用户选中的录音文件（连同已生成的分析结果）。
     * 需要「所有文件访问」权限，否则 File.delete() 会失败。
     * @return Pair(成功条数, 失败条数)
     */
    suspend fun deleteRecords(targets: List<CallRecord>): Pair<Int, Int> = withContext(Dispatchers.IO) {
        var ok = 0
        var failed = 0
        val deletedIds = mutableListOf<String>()
        for (record in targets) {
            val file = File(record.filePath)
            val deleted = runCatching { file.exists() && file.delete() }.getOrDefault(false)
            if (deleted) {
                ok++
                deletedIds.add(record.fileName)
                store.remove(record.fileName)
            } else {
                failed++
                Log.w(TAG, "删除失败: ${record.filePath}")
            }
        }
        if (deletedIds.isNotEmpty()) {
            val idSet = deletedIds.toHashSet()
            _records.value = _records.value.filterNot { it.fileName in idSet }
        }
        Log.i(TAG, "删除录音完成：成功 $ok，失败 $failed")
        ok to failed
    }

    fun resultOf(fileName: String): CallAnalysisResult? =
        _records.value.firstOrNull { it.fileName == fileName }?.result ?: store.get(fileName)

    fun deleteResult(fileName: String) {
        store.remove(fileName)
        updateRecord(fileName) { it.copy(checkState = AnalysisState.NONE, result = null) }
    }

    /** 导出全部已分析结果为 CSV，写到系统「下载」目录。返回写入的文件名。 */
    suspend fun exportCsv(): String? = withContext(Dispatchers.IO) {
        val analyzed = _records.value.filter { it.result != null }
        if (analyzed.isEmpty()) return@withContext null
        val sb = StringBuilder()
        sb.appendLine("联系人,号码,通话时间,时长秒,分类,意图,摘要,大纲,待办,情感,紧急度,来源,转写长度")
        val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        for (r in analyzed) {
            val a = r.result!!
            sb.append(csv(r.displayTitle)).append(',')
                .append(csv(r.phoneNumber)).append(',')
                .append(csv(timeFmt.format(Date(r.startTimeMs)))).append(',')
                .append(r.durationMs / 1000).append(',')
                .append(csv(a.category)).append(',')
                .append(csv(a.intent)).append(',')
                .append(csv(a.summary)).append(',')
                .append(csv(a.outline.joinToString("；"))).append(',')
                .append(csv(a.actionItems.joinToString("；"))).append(',')
                .append(csv(a.sentiment)).append(',')
                .append(csv(a.urgency)).append(',')
                .append(csv(a.source)).append(',')
                .append(a.transcript.length).appendLine()
        }
        val name = "通话录音分析_${SimpleDateFormat("yyyyMMdd_HHmm", Locale.CHINA).format(Date())}.csv"
        writeToDownloads(name, "text/csv", sb.toString().toByteArray())
        name
    }

    private fun csv(value: String): String =
        "\"" + value.replace("\"", "\"\"").replace("\n", " ") + "\""

    private fun writeToDownloads(name: String, mime: String, bytes: ByteArray): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = appContext.contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: return false
                appContext.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                File(dir, name).writeBytes(bytes)
            }
            true
        }.getOrElse { e ->
            Log.e(TAG, "导出失败: ${e.message}", e)
            false
        }
    }

    fun fillDuration(record: CallRecord) {
        if (record.durationMs > 0) return
        val retriever = MediaMetadataRetriever()
        val duration = runCatching {
            retriever.setDataSource(record.filePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        }.getOrDefault(0L)
        runCatching { retriever.release() }
        updateRecord(record.fileName) { it.copy(durationMs = duration) }
    }
}
