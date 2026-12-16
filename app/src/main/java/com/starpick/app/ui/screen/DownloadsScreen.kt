package com.starpick.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.starpick.app.AppContainer
import com.starpick.app.core.model.DownloadTask
import com.starpick.app.core.model.OfflineTitleGroup
import com.starpick.app.core.model.groupOfflineTitles
import com.starpick.app.core.model.isActiveDownload
import com.starpick.app.ui.component.EmptyState
import com.starpick.app.ui.component.StatusPill
import com.starpick.app.ui.component.settingsCard
import com.starpick.app.ui.theme.Accent
import com.starpick.app.ui.theme.Ink

@Composable
fun DownloadsScreen(container: AppContainer, onBack: () -> Unit) {
    val jobs by container.store.downloads.collectAsState()
    val sources by container.store.sources.collectAsState()
    val titleGroups = remember(jobs) { groupOfflineTitles(jobs) }
    val activeCount = remember(jobs) { jobs.count { it.isActiveDownload } }
    val completedCount = remember(jobs) { jobs.count { it.status == DownloadTask.Status.DONE } }
    val failedCount = jobs.size - activeCount - completedCount
    var collapsedGroups by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var removeKey by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmClearCompleted by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text("离线下载", style = MaterialTheme.typography.titleLarge, color = Ink.Text1)
        }

        if (jobs.isNotEmpty()) {
            FlowRow(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "进行中 $activeCount · 已完成 $completedCount · 失败 $failedCount",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Text2,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
                if (completedCount > 0) {
                    TextButton(onClick = { confirmClearCompleted = true }) { Text("清除完成记录") }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            state = rememberLazyListState(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (titleGroups.isEmpty()) {
                item {
                    EmptyState(
                        title = "还没有离线下载",
                        description = "在影视详情的选集区点「离线下载」，选择剧集后加入队列。",
                        icon = Icons.Filled.Download,
                    )
                }
            }
            titleGroups.forEach { group ->
                val expandable = group.tasks.size > 1
                val open = !expandable || group.key !in collapsedGroups
                item(key = "title:${group.key}") {
                    OfflineTitleCard(
                        group = group,
                        sourceName = sources.firstOrNull { it.id == group.sourceId }?.name,
                        expandable = expandable,
                        expanded = open,
                        onExpand = {
                            collapsedGroups = ArrayList(
                                if (open) collapsedGroups + group.key else collapsedGroups - group.key,
                            )
                        },
                        singleTask = if (!expandable) {
                            {
                                val task = group.tasks.single()
                                OfflineTaskRow(
                                    task = task,
                                    onRetry = { container.downloadManager.retry(task) },
                                    onRemove = { removeKey = task.key },
                                    nested = true,
                                )
                            }
                        } else null,
                    )
                }
                if (expandable && open) items(group.tasks, key = { "task:${it.key}" }) { task ->
                    OfflineTaskRow(
                        task = task,
                        onRetry = { container.downloadManager.retry(task) },
                        onRemove = { removeKey = task.key },
                    )
                }
            }
        }
    }

    if (confirmClearCompleted) {
        AlertDialog(
            onDismissRequest = { confirmClearCompleted = false },
            title = { Text("清除所有已完成记录？") },
            text = { Text("进行中的任务和失败记录会保留。此操作不会清除视频缓存。") },
            dismissButton = { TextButton(onClick = { confirmClearCompleted = false }) { Text("返回") } },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearCompleted = false
                    container.downloadManager.clearCompleted()
                }) { Text("清除记录", color = MaterialTheme.colorScheme.error) }
            },
        )
    }

    jobs.firstOrNull { it.key == removeKey }?.let { task ->
        val ongoing = task.isActiveDownload
        AlertDialog(
            onDismissRequest = { removeKey = null },
            title = { Text(if (ongoing) "取消下载？" else "移除下载记录？") },
            text = {
                Text("${task.title} · ${task.displayEpisode()}\n已缓存的数据不会在这里清除。")
            },
            dismissButton = { TextButton(onClick = { removeKey = null }) { Text("返回") } },
            confirmButton = {
                TextButton(onClick = {
                    removeKey = null
                    container.downloadManager.cancel(task.key)
                }) { Text(if (ongoing) "取消下载" else "移除记录", color = MaterialTheme.colorScheme.error) }
            },
        )
    }
}

@Composable
private fun OfflineTitleCard(
    group: OfflineTitleGroup,
    sourceName: String?,
    expandable: Boolean,
    expanded: Boolean,
    onExpand: () -> Unit,
    singleTask: (@Composable () -> Unit)?,
) {
    Column(Modifier.settingsCard()) {
        Row(
            Modifier.fillMaxWidth()
                .then(if (expandable) Modifier.clickable(onClick = onExpand) else Modifier)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(width = 42.dp, height = 56.dp).clip(RoundedCornerShape(8.dp)).background(Ink.Selected),
                contentAlignment = Alignment.Center,
            ) {
                if (group.cover.isBlank()) Icon(Icons.Filled.Download, contentDescription = null, tint = Ink.Text3)
                else AsyncImage(
                    model = group.cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    group.title,
                    color = Ink.Text1,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val episodeCount = group.tasks.map { it.episodeIndex }.distinct().size
                val countLabel = if (episodeCount == group.tasks.size) "$episodeCount 集"
                    else "$episodeCount 集 · ${group.tasks.size} 条线路记录"
                Text(
                    listOfNotNull(sourceName, countLabel).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Text2,
                )
            }
            if (expandable) {
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                )
            }
        }
        singleTask?.invoke()
    }
}

@Composable
private fun OfflineTaskRow(
    task: DownloadTask,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    nested: Boolean = false,
) {
    val (status, color) = when (task.status) {
        DownloadTask.Status.QUEUED -> "排队中" to Ink.Text2
        DownloadTask.Status.DOWNLOADING -> "下载中" to Accent.Brand
        DownloadTask.Status.DONE -> "已完成" to Accent.Online
        DownloadTask.Status.FAILED -> "失败" to Accent.New
    }
    val ongoing = task.isActiveDownload
    Column(
        Modifier.fillMaxWidth()
            .then(if (nested) Modifier.padding(start = 8.dp) else Modifier.padding(start = 12.dp).settingsCard())
            .padding(start = 12.dp, end = 4.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                task.displayEpisode(),
                color = Ink.Text1,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (task.status == DownloadTask.Status.FAILED) {
                TextButton(onClick = onRetry) { Text("重试", color = Accent.Brand) }
            }
            IconButton(onClick = onRemove) {
                Icon(
                    if (ongoing) Icons.Filled.Close else Icons.Filled.DeleteOutline,
                    if (ongoing) "取消下载 ${task.displayEpisode()}" else "移除 ${task.displayEpisode()} 的记录",
                    tint = Ink.Text2,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill(status, color)
            Text("线路 ${task.lineIndex + 1}", style = MaterialTheme.typography.labelMedium, color = Ink.Text2)
        }
        if (task.status == DownloadTask.Status.DOWNLOADING) {
            val progress = Modifier.fillMaxWidth().padding(top = 5.dp, end = 8.dp)
                .height(4.dp).clip(RoundedCornerShape(2.dp))
            if (task.total > 0) {
                val done = task.done.coerceIn(0, task.total)
                LinearProgressIndicator(progress = { done.toFloat() / task.total }, modifier = progress)
                if (task.total > 1) {
                    Text("已完成 $done / ${task.total} 个分片", style = MaterialTheme.typography.labelSmall, color = Ink.Text2)
                }
            } else {
                LinearProgressIndicator(modifier = progress)
            }
        }
        if (task.status == DownloadTask.Status.FAILED) {
            Text(
                task.error.ifBlank { "下载未完成，请重试。" },
                modifier = Modifier.padding(end = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = Ink.Text2,
            )
        }
    }
}

private fun DownloadTask.displayEpisode(): String = episodeName.ifBlank { "第 ${episodeIndex + 1} 集" }
