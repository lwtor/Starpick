package com.starpick.app.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starpick.app.core.model.EpisodeDownloadSelection
import com.starpick.app.ui.component.settingsCard
import com.starpick.app.ui.theme.Ink

@Composable
internal fun DetailDownloadActions(
    selection: EpisodeDownloadSelection?,
    unavailableHint: String?,
    onDownload: () -> Unit,
    onOpenDownloads: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .settingsCard()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("离线下载", style = MaterialTheme.typography.titleSmall, color = Ink.Text1)
        if (selection != null) {
            Text(selection.lineLabel(), style = MaterialTheme.typography.bodySmall, color = Ink.Text2)
        }
        Text(
            unavailableHint ?: "本线路有 ${selection?.downloadableIndexes?.size ?: 0} 集可下载",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.Text2,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = onDownload,
                enabled = selection?.hasDownloadableEpisodes == true,
            ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("选择下载", Modifier.padding(start = 6.dp))
            }
            TextButton(onClick = onOpenDownloads) { Text("下载管理") }
        }
    }
}

private fun EpisodeDownloadSelection.lineLabel(): String =
    listOf(item.sourceName, lineName).filter { it.isNotBlank() }.distinct().joinToString(" · ")

@Composable
internal fun DownloadEpisodesDialog(
    selection: EpisodeDownloadSelection,
    onDismiss: () -> Unit,
    onConfirm: (Set<Int>) -> Unit,
) {
    var picked by remember(selection) {
        mutableStateOf(
            if (selection.episodes.size == 1) selection.downloadableIndexes else emptySet(),
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("离线下载") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(selection.item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            selection.lineLabel(),
                            style = MaterialTheme.typography.labelMedium,
                            color = Ink.Text2,
                        )
                        Text(
                            "选集后加入队列，进度和失败原因在「下载管理」查看。",
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.Text2,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            TextButton(
                                onClick = {
                                    picked = if (picked == selection.downloadableIndexes) emptySet()
                                    else selection.downloadableIndexes
                                },
                            ) {
                                Text(if (picked == selection.downloadableIndexes) "取消全选" else "全选可下载")
                            }
                            Text(
                                "已选 ${picked.size}/${selection.downloadableIndexes.size} 集",
                                style = MaterialTheme.typography.labelMedium,
                                color = Ink.Text2,
                                modifier = Modifier.padding(vertical = 14.dp),
                            )
                        }
                    }
                }
                items(selection.episodes.size) { index ->
                    val supported = index in selection.downloadableIndexes
                    val label = selection.episodes[index].name.ifBlank { "第 ${index + 1} 集" }
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .toggleable(
                                value = index in picked,
                                enabled = supported,
                                role = Role.Checkbox,
                                onValueChange = { checked ->
                                    picked = if (checked) picked + index else picked - index
                                },
                            )
                            .heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = index in picked, enabled = supported, onCheckedChange = null)
                        Column {
                            Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (!supported) {
                                Text("不是可下载的直链", style = MaterialTheme.typography.labelSmall, color = Ink.Text3)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(picked) }, enabled = picked.isNotEmpty()) {
                Text("下载 ${picked.size} 集")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
