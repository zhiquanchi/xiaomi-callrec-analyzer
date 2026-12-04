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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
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

private fun categoryColor(category: String): Color = when (category) {
    "快递物流" -> Color(0xFF2F7CF6)
    "外卖生鲜" -> Color(0xFFFF7A45)
    "银行金融" -> Color(0xFF1F9D6B)
    "保险理财" -> Color(0xFF6E56CF)
    "房产中介" -> Color(0xFFB7791F)
    "求职招聘" -> Color(0xFF0E9AA7)
    "政务公共服务" -> Color(0xFF3D6BB3)
    "电商客服" -> Color(0xFFE0526B)
    "运营商" -> Color(0xFF5B7CFA)
    "推销骚扰" -> Color(0xFFD64545)
    "亲友" -> Color(0xFFE8871E)
    "工作同事" -> Color(0xFF7A5AF8)
    "医疗健康" -> Color(0xFF16A394)
    else -> Color(0xFF7C8398)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallRecScreen(
    onOpenDetail: (String) -> Unit,
    onOpenRealtime: () -> Unit,
    onOpenSettings: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val records by CallRecController.records.collectAsState()
    val loading by CallRecController.loading.collectAsState()
    val hasPermission by CallRecController.hasPermission.collectAsState()
    val running by CallRecController.running.collectAsState()
    val progressText by CallRecController.progressText.collectAsState()
    val progressFraction by CallRecController.progressFraction.collectAsState()
    val scanMessage by CallRecController.scanMessage.collectAsState()

    val context = LocalContext.current
    // 远程模式下的副标题，避免仍写着「离线分析」；返回本页时会重新读取配置
    val remoteMode = remember { RemoteLlmStore.load(context).isReady }

    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("全部") }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var filterOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val selection = rememberSwipeSelectState<String>()
    val listState = rememberLazyListState()
    var confirmDelete by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }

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
    val analyzedCount = records.count { it.result != null }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = {
                    Column {
                        Text("通话录音", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            if (remoteMode) "远程模型 · 转写本地" else "本地模型 · 离线分析",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                // 顶部只留次要操作，主要操作统一下沉到底部拇指区
                actions = {
                    IconButton(onClick = {
                        scope.launch {
                            exportMessage = CallRecController.exportCsv()
                                ?.let { "已导出到下载目录：$it" } ?: "还没有可导出的分析结果"
                        }
                    }) {
                        Icon(Icons.Default.FileDownload, "导出 CSV", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Default.Settings, "更多", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.Settings, null) },
                                text = { Text("模型与内存设置") },
                                onClick = {
                                    menuOpen = false
                                    onOpenSettings()
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.CheckCircle, null) },
                                text = { Text("进入多选") },
                                onClick = {
                                    menuOpen = false
                                    selection.selectionMode = true
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.Close, null) },
                                text = { Text("取消当前分析") },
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
                SelectionActionBar(
                    count = selection.count,
                    running = running,
                    onCancel = {
                        selection.clear()
                        selection.selectionMode = false
                    },
                    onDelete = { confirmDelete = true }
                )
            } else {
                // 主要操作全部放在底部拇指可达区（Material 建议 ≥48dp 触控区，3~5 个入口）
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                    NavigationBarItem(
                        selected = searchOpen,
                        onClick = {
                            searchOpen = !searchOpen
                            if (!searchOpen) query = ""
                        },
                        icon = { Icon(Icons.Default.Search, null) },
                        label = { Text("搜索") }
                    )
                    NavigationBarItem(
                        selected = filterOpen || filter != "全部",
                        onClick = { filterOpen = true },
                        icon = { Icon(Icons.Default.FilterList, null) },
                        label = { Text("筛选") }
                    )
                    NavigationBarItem(
                        selected = false,
                        onClick = { selection.selectionMode = true },
                        icon = { Icon(Icons.Default.CheckCircle, null) },
                        label = { Text("选择") }
                    )
                    NavigationBarItem(
                        selected = false,
                        onClick = onOpenRealtime,
                        icon = { Icon(Icons.Default.Mic, null) },
                        label = { Text("转写") }
                    )
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (!hasPermission) PermissionCard()

            if (records.isEmpty() && loading) {
                SkeletonStatsCard(Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            } else {
                StatsCard(
                    total = records.size,
                    analyzed = analyzedCount,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            if (running || progressText != null) {
                ProgressCard(
                    text = progressText ?: "准备中…",
                    fraction = progressFraction,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            if (searchOpen) {
                SearchField(
                    value = query,
                    onChange = { query = it },
                    focusRequester = searchFocus
                )
                LaunchedEffect(Unit) { runCatching { searchFocus.requestFocus() } }
            }

            if (filter != "全部") {
                ActiveFilterRow(filter) { filter = "全部" }
            }

            if (scanMessage != null) {
                Text(
                    scanMessage!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
                )
            }

            if (filtered.isEmpty()) {
                if (loading && records.isEmpty()) {
                    // 首次冷启动：用骨架屏占位，比「正在扫描…」更少视觉抖动
                    Spacer(Modifier.height(6.dp))
                    SkeletonCallList(rows = 7)
                } else {
                    EmptyState(loading, hasPermission)
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .swipeSelect(
                            state = selection,
                            listState = listState,
                            keyForIndex = { filtered.getOrNull(it)?.fileName },
                            activation = listOf(
                                SwipeSelectActivation.LongPress(`when` = ActivationWhen.Always),
                                SwipeSelectActivation.Pan()
                            )
                        )
                ) {
                    items(filtered, key = { it.fileName }) { record ->
                        CallCard(
                            record = record,
                            selectionMode = selection.isSelectionMode,
                            selected = selection.isSelected(record.fileName),
                            onAnalyze = { CallRecController.analyzeOne(record) },
                            onClick = {
                                if (selection.isSelectionMode) selection.toggle(record.fileName)
                                else onOpenDetail(record.fileName)
                            }
                        )
                    }
                }
            }
        }
    }

    if (filterOpen) {
        FilterSheet(
            current = filter,
            categories = records.mapNotNull { it.result?.category }.distinct(),
            onDismiss = { filterOpen = false },
            onSelect = {
                filter = it
                filterOpen = false
            }
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除录音") },
            text = { Text("将删除选中的 ${selection.count} 条通话录音文件（含已生成的分析结果），文件从手机中永久删除，无法恢复。") },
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

/* ---------------- 底部操作区 ---------------- */

@Composable
private fun SelectionActionBar(
    count: Int,
    running: Boolean,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 12.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("已选 $count 条", fontWeight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onCancel) { Text("取消") }
            Spacer(Modifier.width(8.dp))
            Button(
                enabled = count > 0 && !running,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                onClick = onDelete
            ) {
                Icon(Icons.Default.Delete, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("删除")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterSheet(
    current: String,
    categories: List<String>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text("筛选", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Text("分析状态", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("全部", "未分析", "已分析").forEach { label ->
                    SelectablePill(label, current == label) { onSelect(label) }
                }
            }
            if (categories.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text("通话分类", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    categories.forEach { label ->
                        SelectablePill(label, current == label, dotColor = categoryColor(label)) { onSelect(label) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectablePill(
    label: String,
    active: Boolean,
    dotColor: Color? = null,
    onClick: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        onClick = onClick
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (dotColor != null) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (active) Color.White else dotColor))
                Spacer(Modifier.width(6.dp))
            }
            Text(
                label,
                fontSize = 13.sp,
                color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
            )
        }
    }
}

/* ---------------- 列表页组件 ---------------- */

@Composable
private fun StatsCard(total: Int, analyzed: Int, modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Brush.linearGradient(listOf(primary, secondary)))
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("$total", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("条通话录音", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.85f))
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("已分析 $analyzed", style = MaterialTheme.typography.titleSmall, color = Color.White)
                    Text("未分析 ${(total - analyzed).coerceAtLeast(0)}", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.85f))
                }
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { if (total == 0) 0f else analyzed.toFloat() / total },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                color = Color.White,
                trackColor = Color.White.copy(alpha = 0.25f)
            )
        }
    }
}

@Composable
private fun ProgressCard(text: String, fraction: Float, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(top = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape)
            )
        }
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, focusRequester: FocusRequester) {
    TextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .focusRequester(focusRequester),
        placeholder = { Text("搜索联系人或转写内容", fontSize = 14.sp) },
        leadingIcon = { Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        singleLine = true,
        shape = RoundedCornerShape(18.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent
        )
    )
}

@Composable
private fun ActiveFilterRow(filter: String, onClear: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            onClick = onClear
        ) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(filter, fontSize = 12.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Default.Close, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}

@Composable
private fun CallCard(
    record: CallRecord,
    selectionMode: Boolean,
    selected: Boolean,
    onAnalyze: () -> Unit,
    onClick: () -> Unit
) {
    val accent = record.result?.let { categoryColor(it.category) } ?: MaterialTheme.colorScheme.primary
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (selected) 0.dp else 1.dp)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selectionMode) {
                Checkbox(checked = selected, onCheckedChange = { onClick() }, modifier = Modifier.size(40.dp))
                Spacer(Modifier.width(6.dp))
            }
            Avatar(record.displayTitle, accent)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        record.displayTitle,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    record.result?.let {
                        Spacer(Modifier.width(8.dp))
                        CategoryBadge(it.category)
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    buildString {
                        append(timeFormat.format(Date(record.startTimeMs)))
                        append(" · ")
                        append(formatDuration(record.durationMs))
                        if (record.phoneNumber.isNotBlank()) {
                            append(" · ")
                            append(record.phoneNumber)
                        }
                    },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val intent = record.result?.intent
                when {
                    intent != null -> {
                        Spacer(Modifier.height(4.dp))
                        Text(intent, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    record.checkState == AnalysisState.RUNNING -> {
                        Spacer(Modifier.height(4.dp))
                        val partial = record.partialIntent.takeIf { it.isNotBlank() }
                            ?: record.partialTranscript.replace("\n", " ").takeLast(40)
                        Text(
                            if (partial.isBlank()) "正在转写…" else "转写中：$partial",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    record.checkState == AnalysisState.FAILED -> {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            record.errorMessage ?: "分析失败",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            if (!selectionMode && record.result == null) {
                FilledIconButton(
                    onClick = onAnalyze,
                    enabled = record.checkState != AnalysisState.RUNNING,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.primary
                    ),
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Default.AutoAwesome, "分析这一条", Modifier.size(20.dp))
                }
            } else {
                Icon(
                    Icons.Default.PlayArrow,
                    null,
                    tint = accent.copy(alpha = 0.7f),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun Avatar(name: String, color: Color) {
    val initial = name.trim().take(1).ifBlank { "?" }
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
    ) {
        Text(initial, color = color, fontWeight = FontWeight.Bold, fontSize = 17.sp)
    }
}

@Composable
private fun CategoryBadge(category: String) {
    val color = categoryColor(category)
    Box(
        Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(category, fontSize = 10.sp, color = color, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun EmptyState(loading: Boolean, hasPermission: Boolean) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            if (hasPermission) Icons.Default.Inbox else Icons.Default.Lock,
            null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.outline
        )
        Spacer(Modifier.height(12.dp))
        Text(
            when {
                loading -> "正在扫描录音目录…"
                !hasPermission -> "授权后即可看到通话录音"
                else -> "没有匹配的通话录音"
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PermissionCard() {
    val context = LocalContext.current
    Card(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Lock, null)
                Spacer(Modifier.width(8.dp))
                Text("需要「所有文件访问」权限", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "通话录音在 /storage/emulated/0/MIUI/sound_recorder/call_rec/ ，Android 11+ 需要该权限才能直接读取。",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(10.dp))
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

/* ---------------- 详情页 ---------------- */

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

    fun togglePlay() {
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
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = { Text(record.displayTitle, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } }
            )
        },
        // 详情页的主要操作同样下沉到底部，单手可达
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 12.dp) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { togglePlay() },
                        modifier = Modifier.weight(1.2f).height(48.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (playing) "停止" else "播放")
                    }
                    if (running && record.checkState == AnalysisState.RUNNING) {
                        OutlinedButton(
                            onClick = { CallRecController.cancel() },
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Icon(Icons.Default.Stop, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("停止")
                        }
                    } else {
                        OutlinedButton(
                            onClick = { CallRecController.analyzeOne(record) },
                            enabled = !running,
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (record.result != null) "重新分析" else "分析")
                        }
                    }
                    FilledIconButton(
                        onClick = { confirmDelete = true },
                        modifier = Modifier.size(48.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) { Icon(Icons.Default.Delete, "删除录音") }
                }
            }
        }
    ) { padding ->
        val result = record.result
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp)
        ) {
            HeaderCard(record)
            Spacer(Modifier.height(12.dp))

            when {
                record.checkState == AnalysisState.RUNNING -> InfoCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(if (record.partialTranscript.isBlank()) "正在转写…" else "正在转写（实时）…")
                    }
                    if (record.partialTranscript.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            record.partialTranscript,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 12,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "已识别 ${record.partialTranscript.length} 字 · 觉得没用可以直接删",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (record.partialIntent.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    "初步判断：${record.partialIntent}",
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }
                result == null -> InfoCard {
                    Text("还没有分析这条录音", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "点底部「分析」用本地模型转写并生成意图与大纲。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    IntentCard(result)
                    Spacer(Modifier.height(12.dp))
                    SectionCard("摘要") { Text(result.summary.ifBlank { "（无）" }) }
                    if (result.outline.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        SectionCard("大纲") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                result.outline.forEachIndexed { index, item ->
                                    Row {
                                        Box(
                                            Modifier
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                "${index + 1}",
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.primary,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Text(item, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    }
                    if (result.actionItems.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        SectionCard("待办") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                result.actionItems.forEach { item ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.CheckCircle, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.secondary)
                                        Spacer(Modifier.width(8.dp))
                                        Text(item, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    SectionCard("转写全文") {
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
                    Spacer(Modifier.height(16.dp))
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
                        // 分析中删除：先停掉 ASR/LLM，再删文件
                        CallRecController.cancel()
                        CallRecController.deleteRecords(listOf(record))
                        onBack()
                    }
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun HeaderCard(record: CallRecord) {
    val accent = record.result?.let { categoryColor(it.category) } ?: MaterialTheme.colorScheme.primary
    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(record.displayTitle, accent)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(record.displayTitle, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                if (record.phoneNumber.isNotBlank()) {
                    Text(record.phoneNumber, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "${timeFormat.format(Date(record.startTimeMs))} · ${formatDuration(record.durationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            record.result?.let { CategoryBadge(it.category) }
        }
    }
}

@Composable
private fun IntentCard(result: CallAnalysisResult) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Brush.linearGradient(listOf(primary, secondary)))
                .padding(18.dp)
        ) {
            Text("通话意图", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.85f))
            Spacer(Modifier.height(4.dp))
            Text(result.intent, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(result.sentiment, Color.White)
                Pill("紧急度 ${result.urgency}", Color.White)
                Pill(
                    when (result.source) {
                        "remote" -> "远程模型"
                        "llm" -> "本地模型"
                        else -> "规则"
                    },
                    Color.White
                )
            }
        }
    }
}

@Composable
private fun Pill(text: String, color: Color) {
    Box(
        Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.18f))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(text, fontSize = 11.sp, color = color, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun InfoCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "--:--"
    val totalSec = ms / 1000
    val min = totalSec / 60
    val sec = totalSec % 60
    return if (min > 0) "${min}分${sec}秒" else "${sec}秒"
}
