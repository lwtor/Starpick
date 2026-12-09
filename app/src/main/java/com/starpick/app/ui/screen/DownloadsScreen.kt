package com.starpick.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starpick.app.AppContainer
import com.starpick.app.core.model.DownloadTask
import com.starpick.app.ui.component.EmptyState
import com.starpick.app.ui.component.GhostButton
import com.starpick.app.ui.theme.Accent
import com.starpick.app.ui.theme.Ink

/**
 * 离线下载管理：列出所有下载任务，显示进度，支持取消 / 重试 / 清除已完成。
 *
 * 只展示任务状态，不在这里发起"选集"——下载入口在详情页选集区，避免一个功能两个入口。
 */
@Composable
fun DownloadsScreen(container: AppContainer, onBack: () -> Unit) {
    val jobs by container.downloadManager.jobs.collectAsState()
    val finished = jobs.count { it.isFinished }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = Ink.Text1)
            }
            Text("离线下载", style = MaterialTheme.typography.titleLarge, color = Ink.Text1)
        }

        if (jobs.isEmpty()) {
            EmptyState(
                title = "还没有离线下载",
                description = "进入影视详情，在选集里点「缓存」即可离线观看",
                actionLabel = "返回",
                onAction = onBack,
            )
            return@Column
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "共 ${jobs.size} 项 · 已完成 ${jobs.count { it.status == DownloadTask.Status.DONE }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Text2,
                    )
                    Spacer(Modifier.weight(1f))
                    if (finished > 0) {
                        Text(
                            "清除已完成",
                            style = MaterialTheme.typography.labelMedium,
                            color = Accent.Brand,
                            modifier = Modifier.clickable { container.downloadManager.clearFinished() },
                        )
                    }
                }
            }
            items(jobs, key = { it.key }) { task -> DownloadRow(task, container) }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun DownloadRow(task: DownloadTask, container: AppContainer) {
    val (statusText, statusColor) = when (task.status) {
        DownloadTask.Status.QUEUED -> "排队中" to Ink.Text2
        DownloadTask.Status.DOWNLOADING -> "下载中 ${task.done}/${task.total}" to Accent.Brand
        DownloadTask.Status.DONE -> "已完成 · 可离线观看" to Accent.Online
        DownloadTask.Status.FAILED -> "失败：${task.error}" to Accent.New
    }
    val fraction = if (task.total > 0) task.done.toFloat() / task.total else 0f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Ink.Card)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    task.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink.Text1,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    task.episodeName.ifBlank { "第 ${task.episodeIndex + 1} 集" },
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (task.status == DownloadTask.Status.FAILED) {
                IconButton(onClick = { container.downloadManager.retry(task) }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "重试", tint = Accent.Brand)
                }
            }
            if (task.status == DownloadTask.Status.QUEUED || task.status == DownloadTask.Status.DOWNLOADING) {
                IconButton(onClick = { container.downloadManager.cancel(task.key) }) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "取消", tint = Ink.Text2)
                }
            } else {
                IconButton(onClick = { container.downloadManager.cancel(task.key) }) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "删除", tint = Ink.Text3)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (task.status == DownloadTask.Status.DOWNLOADING || task.status == DownloadTask.Status.DONE) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Ink.Selected),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceIn(0f, 1f))
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (task.status == DownloadTask.Status.DONE) Accent.Online else Accent.Brand),
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        Text(statusText, style = MaterialTheme.typography.labelMedium, color = statusColor)
    }
}
