package com.starpick.app.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starpick.app.AppContainer
import com.starpick.app.core.api.MAX_SOURCE_IMPORT_LENGTH
import com.starpick.app.core.api.SourceHealth
import com.starpick.app.core.api.SourceImportPlan
import com.starpick.app.core.api.planSourceImport
import com.starpick.app.core.model.SourceSite
import com.starpick.app.ui.component.EmptyState
import com.starpick.app.ui.component.GhostButton
import com.starpick.app.ui.component.PrimaryButton
import com.starpick.app.ui.component.StatusPill
import com.starpick.app.ui.component.settingsCard
import com.starpick.app.ui.theme.Accent
import com.starpick.app.ui.theme.Ink
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 内容源的探活结果。
 *
 * 存在导航层而不是页面里：检测是用户主动点出来的结果，切走再回来不该归零重跑 ——
 * 那正是上一版「动不动就检测」的毛病。进程活着，结论就留着。
 */
class SourceHealthUiState {
    val health = mutableStateMapOf<String, SourceHealth>()
    var checking by mutableStateOf(false)
    var done by mutableIntStateOf(0)
    var total by mutableIntStateOf(0)
}

/**
 * 内容源管理（设置里的二级页）。
 *
 * 采集源属于「配一次就不管」的设置项，长期摆在设置首屏会挤掉真正常看的东西
 * （缓存占用、版本更新）。这里收进独立页面，首屏只留一行摘要。
 *
 * 不做进页面自动探活 —— 用户配了七八个源，
 * 每进一次设置就打十几个请求既慢又容易被源站限流；要结论就点一次。
 */
@Composable
fun SourceScreen(
    container: AppContainer,
    state: SourceHealthUiState,
    onBack: () -> Unit,
) {
    val sources by container.store.sources.collectAsState()
    val scope = rememberCoroutineScope()
    var showAddSheet by remember { mutableStateOf(false) }
    var showImport by rememberSaveable { mutableStateOf(false) }
    var importNotice by rememberSaveable { mutableStateOf<String?>(null) }
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    var saveError by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler(onBack = onBack)

    // 检测挂在页面 scope 上：退出页面即取消。取消后把标记复位，否则下次进来会卡在「检测中」。
    DisposableEffect(Unit) {
        onDispose {
            state.checking = false
            state.done = 0
        }
    }

    val checkAll: () -> Unit = {
        if (!state.checking && sources.isNotEmpty()) {
            scope.launch {
                state.checking = true
                state.done = 0
                state.total = sources.size
                // 并发探活：每个源独立超时，互不拖累。串行时八个源最坏要等三分钟。
                coroutineScope {
                    sources.forEach { site ->
                        launch {
                            val health = withContext(Dispatchers.IO) {
                                runCatching { container.api.probe(site) }
                                    .getOrDefault(SourceHealth.UNKNOWN)
                            }
                            state.health[site.id] = health
                            state.done += 1
                        }
                    }
                }
                state.checking = false
            }
        }
    }

    val enabledCount = sources.count { it.enabled }
    val onlineCount = sources.count { state.health[it.id] == SourceHealth.ONLINE }
    val offlineCount = sources.count { state.health[it.id] == SourceHealth.OFFLINE }
    val unknownCount = sources.count { state.health[it.id] == SourceHealth.UNKNOWN }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        SourceTopBar(onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Column(
                    modifier = Modifier.settingsCard().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (sources.isEmpty()) "管理视频源" else "已启用 $enabledCount / ${sources.size} 个",
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.Text1,
                    )
                    Text(
                        text = when {
                            sources.isEmpty() -> "支持苹果 CMS V10，可以逐个添加，也可以一次导入多条。"
                            state.checking -> "正在检测 ${state.done} / ${state.total} 个源"
                            onlineCount + offlineCount + unknownCount == 0 -> "连接状态尚未检测"
                            else -> buildString {
                                append("连接正常 $onlineCount · 连接失败 $offlineCount · 超时 $unknownCount")
                                val unchecked = sources.size - onlineCount - offlineCount - unknownCount
                                if (unchecked > 0) append(" · 未检测 $unchecked")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Text2,
                    )
                    if (state.checking && state.total > 0) {
                        LinearProgressIndicator(
                            progress = { (state.done.toFloat() / state.total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { showAddSheet = true }) {
                            Icon(Icons.Filled.Add, contentDescription = null)
                            Text("添加源", Modifier.padding(start = 4.dp))
                        }
                        OutlinedButton(onClick = {
                            importNotice = null
                            showImport = true
                        }) { Text("一键导入") }
                        if (sources.isNotEmpty()) {
                            TextButton(onClick = checkAll, enabled = !state.checking) {
                                Text("全部检测")
                            }
                        }
                    }
                    importNotice?.let {
                        Text(it, color = Ink.Text2, style = MaterialTheme.typography.bodySmall)
                    }
                    saveError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            if (sources.isEmpty()) {
                item {
                    EmptyState(
                        title = "还没有内容源",
                        description = "星匣不内置任何影视内容，源由你自己配置。",
                        icon = Icons.Filled.Dns,
                    )
                }
            } else {
                item {
                    Text(
                        "已配置的源",
                        style = MaterialTheme.typography.titleSmall,
                        color = Ink.Text1,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                items(sources, key = { it.id }) { site ->
                    SourceRow(
                        site = site,
                        health = state.health[site.id],
                        onToggle = { enabled ->
                            saveError = null
                            scope.launch {
                                try {
                                    container.store.setEnabled(site.id, enabled)
                                } catch (_: IOException) {
                                    saveError = "未能更新启用状态，请重试。"
                                }
                            }
                        },
                        onRemove = { removeId = site.id },
                    )
                }
                item {
                    Text(
                        text = "检测只验证接口能否连接，不代表影片一定能播放。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Text2,
                    )
                }
            }
        }
    }

    sources.firstOrNull { it.id == removeId }?.let { site ->
        AlertDialog(
            onDismissRequest = { removeId = null },
            title = { Text("删除内容源？") },
            text = { Text("「${site.name}」将从内容源列表移除。如需保留配置，可以只关闭开关。") },
            dismissButton = { TextButton(onClick = { removeId = null }) { Text("取消") } },
            confirmButton = {
                TextButton(onClick = {
                    removeId = null
                    saveError = null
                    scope.launch {
                        try {
                            container.store.remove(site.id)
                            state.health.remove(site.id)
                        } catch (_: IOException) {
                            saveError = "删除未保存，请重试。"
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
        )
    }

    if (showImport) {
        ImportSourcesDialog(
            container = container,
            sources = sources,
            onDismiss = { showImport = false },
            onImported = {
                importNotice = importSummary(it, imported = true)
                showImport = false
            },
        )
    }

    if (showAddSheet) {
        AddSourceSheet(container = container, onDismiss = { showAddSheet = false })
    }
}

private fun importSummary(plan: SourceImportPlan, imported: Boolean = false): String =
    buildString {
        append(if (imported) "已导入 " else "可导入 ")
        append("${plan.entries.size} 条")
        if (plan.duplicates > 0) append("，跳过重复 ${plan.duplicates} 条")
        if (plan.invalidLines.isNotEmpty()) {
            append("，无效 ${plan.invalidLines.size} 行")
            append("（第 ${plan.invalidLines.take(5).joinToString("、")} 行")
            if (plan.invalidLines.size > 5) append("等")
            append("）")
        }
    }

@Composable
private fun ImportSourcesDialog(
    container: AppContainer,
    sources: List<SourceSite>,
    onDismiss: () -> Unit,
    onImported: (SourceImportPlan) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    var input by rememberSaveable { mutableStateOf("") }
    var clipboardEmpty by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val tooLong = input.length > MAX_SOURCE_IMPORT_LENGTH
    val plan = remember(input, sources) {
        if (tooLong) null else planSourceImport(input, sources.map { it.baseUrl })
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("一键导入") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("粘贴苹果 CMS V10 地址，每行一条。可以只写地址，也可以写名称和地址。")
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it.take(MAX_SOURCE_IMPORT_LENGTH + 1)
                        saveFailed = false
                        clipboardEmpty = false
                    },
                    label = { Text("视频源列表") },
                    placeholder = { Text("示例源 https://example.com/api.php/provide/vod") },
                    minLines = 3,
                    maxLines = 5,
                    enabled = !saving,
                    isError = tooLong,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    enabled = !saving,
                    onClick = {
                        scope.launch {
                            val clip = clipboard.getClipEntry()?.clipData
                            val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                            clipboardEmpty = pasted.isNullOrBlank()
                            if (!pasted.isNullOrBlank()) {
                                input = pasted.take(MAX_SOURCE_IMPORT_LENGTH + 1)
                                saveFailed = false
                            }
                        }
                    },
                ) {
                    Icon(Icons.Filled.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("从剪贴板粘贴", Modifier.padding(start = 6.dp))
                }
                if (clipboardEmpty) Text("剪贴板没有可粘贴的文本。")
                if (tooLong) {
                    Text("内容太长，请分批粘贴。", color = MaterialTheme.colorScheme.error)
                } else if (input.isNotBlank() && plan != null) {
                    Text(importSummary(plan))
                }
                if (saveFailed) {
                    Text("保存失败，原有配置未更改。请重试。", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving && plan?.entries?.isNotEmpty() == true,
                onClick = {
                    saving = true
                    saveFailed = false
                    scope.launch {
                        try {
                            onImported(container.store.importSources(input))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: IOException) {
                            saveFailed = true
                        } finally {
                            saving = false
                        }
                    }
                },
            ) { Text(if (saving) "导入中…" else "导入并启用") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("取消") } },
    )
}

// ---------------------------------------------------------------- 顶栏

@Composable
private fun SourceTopBar(onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = Ink.Text1)
        }
        Text("内容源", style = MaterialTheme.typography.titleLarge, color = Ink.Text1)
    }
}

// ---------------------------------------------------------------- 列表项

@Composable
private fun SourceRow(
    site: SourceSite,
    health: SourceHealth?,
    onToggle: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val (label, color) = when (health) {
        SourceHealth.ONLINE -> "连接正常" to Accent.Online
        SourceHealth.OFFLINE -> "连接失败" to Accent.New
        SourceHealth.UNKNOWN -> "超时" to Accent.Gold
        null -> "未检测" to Ink.Text3
    }
    Column(
        modifier = Modifier.settingsCard().padding(start = 16.dp, end = 8.dp, top = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = site.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = Ink.Text1,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = site.baseUrl.removePrefix("https://").removePrefix("http://").trimEnd('/'),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Text2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = site.enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.semantics { contentDescription = "启用 ${site.name}" },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Accent.Brand,
                    uncheckedThumbColor = Ink.Text2,
                    uncheckedTrackColor = Ink.Selected,
                    uncheckedBorderColor = Ink.LineStrong,
                ),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusPill(text = label, color = color)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = "删除 ${site.name}",
                    tint = Ink.Text2,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------- 添加弹层

/** 添加采集源：底部弹层，只填域名，路径自动补全。 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun AddSourceSheet(container: AppContainer, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Ink.Text1,
        unfocusedTextColor = Ink.Text1,
        focusedBorderColor = Accent.Brand,
        unfocusedBorderColor = Ink.LineStrong,
        focusedContainerColor = Ink.Card,
        unfocusedContainerColor = Ink.Card,
        focusedLabelColor = Accent.Brand,
        unfocusedLabelColor = Ink.Text3,
        cursorColor = Accent.Brand,
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Ink.Raised,
        contentColor = Ink.Text1,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0x38FFFFFF)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 22.dp),
        ) {
            Text(
                text = "添加采集源",
                style = MaterialTheme.typography.titleLarge,
                color = Ink.Text1,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "填写苹果 CMS V10 站点地址，应用不内置任何采集站。",
                style = MaterialTheme.typography.labelMedium,
                color = Ink.Text3,
            )
            Spacer(Modifier.height(18.dp))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("名称（可留空）") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = url,
                onValueChange = {
                    url = it
                    testResult = null
                },
                label = { Text("站点地址") },
                placeholder = { Text("https://example.com", color = Ink.Text3) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "可以填写完整接口地址；只填域名时会自动补全默认路径。",
                style = MaterialTheme.typography.labelSmall,
                color = Ink.Text3,
            )

            testResult?.let { result ->
                Spacer(Modifier.height(10.dp))
                Text(
                    text = result,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (result.startsWith("连接正常")) Accent.Online else Accent.New,
                )
            }

            if (saveFailed) {
                Text("保存失败，请重试。", color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton(
                    text = if (testing) "测试中…" else "测试连接",
                    modifier = Modifier.weight(1f),
                    enabled = !testing && !saving && url.isNotBlank(),
                ) {
                    testing = true
                    testResult = null
                    scope.launch {
                        val site = SourceSite(
                            id = UUID.randomUUID().toString(),
                            name = name.ifBlank { "未命名源" },
                            baseUrl = url.trim(),
                        )
                        val health = withContext(Dispatchers.IO) {
                            runCatching { container.api.probe(site) }
                                .getOrDefault(SourceHealth.UNKNOWN)
                        }
                        if (url.trim() == site.baseUrl) testResult = when (health) {
                            SourceHealth.ONLINE -> "连接正常，可以保存"
                            SourceHealth.OFFLINE -> "连不上，检查地址或网络"
                            SourceHealth.UNKNOWN -> "网络超时没测通，可以先保存，之后在列表里一起检测"
                        }
                        testing = false
                    }
                }
                PrimaryButton(
                    text = if (saving) "保存中…" else "保存并启用",
                    modifier = Modifier.weight(1f),
                    enabled = !saving && url.isNotBlank(),
                ) {
                    saving = true
                    saveFailed = false
                    scope.launch {
                        try {
                            container.store.add(name.ifBlank { "未命名源" }, url)
                            onDismiss()
                        } catch (_: IOException) {
                            saveFailed = true
                        } finally {
                            saving = false
                        }
                    }
                }
            }
        }
    }
}
