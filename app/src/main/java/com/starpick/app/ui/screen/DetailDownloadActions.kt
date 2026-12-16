package com.starpick.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starpick.app.core.model.DownloadTask
import com.starpick.app.ui.component.PrimaryButton
import com.starpick.app.ui.theme.Accent
import com.starpick.app.ui.theme.Ink

@Composable
internal fun DetailEpisodeHeader(
    count: Int,
    selecting: Boolean,
    canDownload: Boolean,
    singleEpisode: Boolean,
    note: String?,
    onStart: () -> Unit,
    onManage: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 8.dp)) {
        Text(
            if (selecting) "选择要下载的集" else if (count > 0) "选集 · 共 $count 集" else "选集",
            style = MaterialTheme.typography.titleMedium,
            color = Ink.Text1,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!selecting) {
                TextButton(onClick = onStart, enabled = canDownload) {
                    Icon(Icons.Filled.Download, contentDescription = null)
                    Text(if (singleEpisode) "立即下载" else "离线下载", Modifier.padding(start = 4.dp))
                }
            }
            TextButton(onClick = onManage) { Text("下载管理") }
        }
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Ink.Text2) }
    }
}

@Composable
internal fun DownloadEpisodeCell(
    number: Int,
    name: String,
    status: DownloadTask.Status?,
    eligible: Boolean,
    picked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    val label = when (status) {
        DownloadTask.Status.DONE -> "已下载"
        DownloadTask.Status.QUEUED -> "排队中"
        DownloadTask.Status.DOWNLOADING -> "下载中"
        DownloadTask.Status.FAILED -> if (eligible) "可重试" else "不可下载"
        null -> if (eligible) null else "不可下载"
    }
    Column(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(if (picked) Ink.Selected else Ink.Card)
            .border(1.dp, if (picked) Accent.Brand else Ink.Line, shape)
            .toggleable(value = picked, enabled = enabled && eligible, role = Role.Checkbox) { onToggle() }
            .semantics { contentDescription = name.ifBlank { "第 ${number} 集" } }
            .padding(horizontal = 2.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                number.toString(),
                style = MaterialTheme.typography.titleSmall,
                color = if (picked) Accent.Brand else if (eligible) Ink.Text1 else Ink.Text2,
            )
            if (picked) Icon(Icons.Filled.Check, contentDescription = null, tint = Accent.Brand, modifier = Modifier.size(12.dp))
        }
        label?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = if (status == DownloadTask.Status.DONE) Accent.Online else Ink.Text2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun DetailDownloadBar(
    pickedCount: Int,
    allSelected: Boolean,
    canSelect: Boolean,
    busy: Boolean,
    onToggleAll: () -> Unit,
    onCancel: () -> Unit,
    onSubmit: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().background(Ink.Raised).padding(horizontal = 20.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel, enabled = !busy) { Text("取消") }
            TextButton(onClick = onToggleAll, enabled = !busy && canSelect) {
                Text(if (allSelected) "取消全选" else "全选可下载")
            }
        }
        PrimaryButton(
            text = if (busy) "正在加入队列…" else "下载 $pickedCount 集",
            enabled = pickedCount > 0 && !busy,
            modifier = Modifier.fillMaxWidth(),
            onClick = onSubmit,
        )
    }
}
