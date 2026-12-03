package com.zeerd.real_timetranscriptionapp.callrec

import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mironlive.swipeselect.ActivationWhen
import io.github.mironlive.swipeselect.SwipeSelectActivation
import io.github.mironlive.swipeselect.rememberSwipeSelectState
import io.github.mironlive.swipeselect.swipeSelect
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallRecScreen(
    onOpenDetail: (String) -> Unit,
    onOpenRealtime: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val records by CallRecController.records.collectAsState()
    val loading by CallRecController.loading.collectAsState()
    val hasPermission by CallRecController.hasPermission.collectAsState()
    val running by CallRecController.running.collectAsState()
    val progressText by CallRecController.progressText.collectAsState()
    val progressFraction by CallRecController.progressFraction.collectAsState()
    val dirPath by CallRecController.dirPath.collectAsState()
    val scanMessage by CallRecController.scanMessage.collectAsState()

    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("全部") }
    var menuOpen by remember { mutableStateOf(false) }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    // 选择状态交给 swipe-select-compose：长按后滑动即可连续选中（Google Photos 风格）
    val selection = rememberSwipeSelectState<String>()
    val listState = rememberLazyListState()
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        CallRecController.refreshPermission()
        if (CallRecController.hasPermission.value) CallRecController.refresh()
    }

    val filtered = remember(records, query, filter) {
        records.filter { r ->
            val matchQuery = query.isBlank() ||
                r.displayTitle.contains(query, true) ||
                r.phoneNumber.contains(query) ||
                (r.result?.intent?.contains(query, true) == true) ||
                (r.result?.transcript?.contains(query, true) == true)
            val matchFilter = when (filter) {
                "已分析" -> r.result != null
                "未分析" -> r.result == null
                "全部" -> true
                else -> r.result?.category == filter
            }
            matchQuery && matchFilter
        }
    }
    val pending = remember(records) { records.filter { it.result == null } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("通话录音分析") },
                actions = {
                    IconButton(onClick = {
                        if (selection.isSelectionMode) {
                            selection.clear()
                            selection.selectionMode = false
                        } else {
                            selection.selectionMode = true
                        }
                    }) {
                        Icon(
                            if (selection.isSelectionMode) Icons.Default.Close else Icons.Default.CheckCircle,
                            contentDescription = if (selection.isSelectionMode) "退出选择" else "选择录音"
                        )
                    }
                    IconButton(onClick = { onOpenRealtime() }) {
                        Icon(Icons.Default.Mic, contentDescription = "实时转写")
                    }
                    IconButton(onClick = {
                        scope.launch {
                            exportMessage = CallRecController.exportCsv()?.let { "已导出到下载目录：$it" } ?: "还没有可导出的分析结果"
                        }
                    }) {
                        Icon(Icons.Default.FileDownload, contentDescription = "导出 CSV")
                    }
                    IconButton(onClick = { CallRecController.refresh() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "重新扫描")
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Default.Settings, contentDescription = "更多")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("取消分析") },
                                enabled = running,
                                onClick = {
                                    menuOpen = false
                                    CallRecController.cancel()
                                }
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (selection.isSelectionMode) {
                Surface(tonalElevation = 3.dp) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("已选 ${selection.count} 条", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = {
                            selection.clear()
                            selection.selectionMode = false
                        }) { Text("取消") }
                        Button(
                            enabled = selection.count > 0 && !running,
                            onClick = { confirmDelete = true }
                        ) {
                            Text("删除选中录音")
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (!hasPermission) {
                PermissionCard()
            }

            if (running || progressText != null) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        progressText ?: "准备中…",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { progressFraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                placeholder = { Text("搜索联系人或转写内容") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true
            )

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val chips = buildList {
                    add("全部")
                    add("未分析")
                    add("已分析")
                    records.mapNotNull { it.result?.category }.distinct().forEach { add(it) }
                }
                ScrollableRow {
                    chips.forEach { label ->
                        FilterChip(
                            selected = filter == label,
                            onClick = { filter = label },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "共 ${records.size} 条 · 已分析 ${records.count { it.result != null }} · 未分析 ${pending.size}",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f)
                )
                if (loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            }
            if (dirPath.isNotBlank()) {
                Text(
                    dirPath,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            scanMessage?.let { msg ->
                Text(
                    msg,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }

            HorizontalDivider()

            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(if (loading) "正在扫描录音目录…" else "没有匹配的通话录音", color = Color.Gray)
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = 24.dp),
                    // 长按任意一条进入选择并滑动连选；选择模式下横向划过也会选中
                    modifier = Modifier
                        .fillMaxSize()
                        .swipeSelect(
                            state = selection,
                            listState = listState,
                            keyForIndex = { filtered.getOrNull(it)?.fileName },
                            activation = listOf(
                                // Idle 和选择模式下都支持「长按后拖动」连选
                                SwipeSelectActivation.LongPress(`when` = ActivationWhen.Always),
                                SwipeSelectActivation.Pan()
                            )
                        )
                ) {
                    items(filtered, key = { it.fileName }) { record ->
                        CallRow(
                            record = record,
                            selectionMode = selection.isSelectionMode,
                            selected = selection.isSelected(record.fileName),
                            onAnalyze = { CallRecController.analyzeOne(record) },
                            onClick = {
                                if (selection.isSelectionMode) {
                                    selection.toggle(record.fileName)
                                } else {
                                    onOpenDetail(record.fileName)
                                }
                            }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        val count = selection.count
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除录音") },
            text = { Text("将删除选中的 $count 条通话录音文件（含已生成的分析结果），文件从手机中永久删除，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    val targets = records.filter { it.fileName in selection.selected }
                    scope.launch {
                        val (ok, failed) = CallRecController.deleteRecords(targets)
                        exportMessage = if (failed == 0) "已删除 $ok 条录音" else "已删除 $ok 条，失败 $failed 条"
                        selection.clear()
                        selection.selectionMode = false
                    }
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
    }

    exportMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { exportMessage = null },
            confirmButton = { TextButton(onClick = { exportMessage = null }) { Text("好") } },
            text = { Text(msg) }
        )
    }
}

@Composable
private fun ScrollableRow(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) { content() }
}

@Composable
private fun PermissionCard() {
    val context = LocalContext.current
    Card(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, null)
                Spacer(Modifier.width(8.dp))
                Text("需要「所有文件访问」权限", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "通话录音存放在 /storage/emulated/0/MIUI/sound_recorder/call_rec/，" +
                    "Android 11+ 需要用「所有文件访问」权限才能直接读取。",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }.onFailure {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    }
                }
            }) { Text("去授权") }
        }
    }
}

@Composable
private fun CallRow(
    record: CallRecord,
    selectionMode: Boolean,
    selected: Boolean,
    onAnalyze: () -> Unit,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            Checkbox(checked = selected, onCheckedChange = { onClick() })
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(record.displayTitle, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                record.result?.let { CategoryBadge(it.category) }
                if (record.checkState == AnalysisState.RUNNING) {
                    Spacer(Modifier.width(8.dp))
                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                }
                if (record.checkState == AnalysisState.FAILED) {
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(14.dp))
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                "${timeFormat.format(Date(record.startTimeMs))} · ${formatDuration(record.durationMs)}" +
                    if (record.phoneNumber.isNotBlank()) " · ${record.phoneNumber}" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val intentText = record.result?.intent
            if (intentText != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    intentText,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (!selectionMode && record.result == null) {
            IconButton(onClick = onAnalyze, enabled = record.checkState != AnalysisState.RUNNING) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = "分析这一条",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        } else {
            Icon(Icons.Default.PlayArrow, null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun CategoryBadge(category: String) {
    val color = when (category) {
        "快递物流", "外卖生鲜" -> Color(0xFF1976D2)
        "银行金融", "保险理财" -> Color(0xFF2E7D32)
        "房产中介", "求职招聘" -> Color(0xFF6A1B9A)
        "政务公共服务" -> Color(0xFF00695C)
        "推销骚扰" -> Color(0xFFC62828)
        "工作同事", "亲友" -> Color(0xFFEF6C00)
        else -> Color(0xFF616161)
    }
    Box(
        Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(category, fontSize = 10.sp, color = color)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallDetailScreen(fileName: String, onBack: () -> Unit) {
    val record = CallRecController.records.collectAsState().value.firstOrNull { it.fileName == fileName }
    val running by CallRecController.running.collectAsState()

    if (record == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("录音不在当前列表里（可能已删除）")
                Spacer(Modifier.height(12.dp))
                Button(onClick = onBack) { Text("返回") }
            }
        }
        return
    }

    var playing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val player = remember { MediaPlayer() }
    DisposableEffect(record.filePath) {
        onDispose {
            runCatching { player.stop() }
            runCatching { player.release() }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(record.displayTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") }
                },
                actions = {
                    IconButton(onClick = {
                        if (playing) {
                            runCatching { player.stop() }
                            playing = false
                        } else {
                            runCatching {
                                player.reset()
                                player.setDataSource(record.filePath)
                                player.prepare()
                                player.start()
                                player.setOnCompletionListener { playing = false }
                                playing = true
                            }
                        }
                    }) {
                        Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow, "播放")
                    }
                }
            )
        }
    ) { padding ->
        val result = record.result
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
        ) {
            Text(
                "${timeFormat.format(Date(record.startTimeMs))} · ${formatDuration(record.durationMs)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (record.phoneNumber.isNotBlank()) {
                Text(record.phoneNumber, style = MaterialTheme.typography.labelMedium)
            }
            Spacer(Modifier.height(12.dp))

            when {
                record.checkState == AnalysisState.RUNNING -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("正在分析…")
                    }
                }
                result == null -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { CallRecController.analyzeOne(record) }, enabled = !running) {
                            Text("开始分析")
                        }
                        TextButton(enabled = !running, onClick = { confirmDelete = true }) {
                            Text("删除录音", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    record.errorMessage?.let {
                        Spacer(Modifier.height(8.dp))
                        Text("上次失败：$it", color = MaterialTheme.colorScheme.error)
                    }
                }
                else -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CategoryBadge(result.category)
                        Spacer(Modifier.width(8.dp))
                        AssistChip(onClick = {}, label = { Text(result.sentiment, fontSize = 11.sp) })
                        Spacer(Modifier.width(6.dp))
                        AssistChip(onClick = {}, label = { Text("紧急度 ${result.urgency}", fontSize = 11.sp) })
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (result.source == "llm") "本地模型" else "规则",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("通话意图", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    Text(result.intent, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(12.dp))

                    Text("摘要", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    Text(result.summary.ifBlank { "（无）" })

                    if (result.outline.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text("大纲", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        result.outline.forEach { item ->
                            Row(Modifier.padding(vertical = 2.dp)) {
                                Text("• ", color = MaterialTheme.colorScheme.primary)
                                Text(item)
                            }
                        }
                    }

                    if (result.actionItems.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text("待办", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        result.actionItems.forEach { item ->
                            Row(Modifier.padding(vertical = 2.dp)) {
                                Icon(Icons.Default.CheckCircle, null, Modifier.size(14.dp).padding(top = 2.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(6.dp))
                                Text(item)
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { CallRecController.analyzeOne(record) }, enabled = !running) {
                            Text("重新分析")
                        }
                        TextButton(
                            enabled = !running,
                            onClick = { confirmDelete = true }
                        ) {
                            Text("删除录音", color = MaterialTheme.colorScheme.error)
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(12.dp))
                    Text("转写全文", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(6.dp))
                    SelectionContainer {
                        Text(
                            result.transcript.ifBlank { "（没有识别到语音）" },
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "ASR ${result.asrCostMs / 1000}s · 模型 ${result.llmCostMs / 1000}s",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        val hasResult = record.result != null
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除录音") },
            text = {
                Text(
                    if (hasResult) "将删除这条通话录音文件和它的本地模型分析结果，文件从手机中永久删除，无法恢复。"
                    else "将删除这条通话录音文件，文件从手机中永久删除，无法恢复。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        runCatching { player.stop() }
                        CallRecController.deleteRecords(listOf(record))
                        onBack()
                    }
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
    }
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "--:--"
    val totalSec = ms / 1000
    val min = totalSec / 60
    val sec = totalSec % 60
    return if (min > 0) "${min}分${sec}秒" else "${sec}秒"
}