package com.starpick.app.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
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
import com.starpick.app.ui.component.GhostButton
import com.starpick.app.ui.theme.Ink

@Composable
internal fun DetailDownloadActions(onDownload: () -> Unit, onOpenDownloads: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GhostButton("离线下载", modifier = Modifier.weight(1f), onClick = onDownload)
        TextButton(onClick = onOpenDownloads) { Text("下载管理") }
    }
}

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
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(selection.item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    text = listOf(selection.item.sourceName, selection.lineName)
                        .filter { it.isNotBlank() }.distinct().joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = Ink.Text2,
                )
                Text(
                    "选择要下载的集。下载进度和失败原因可在「下载管理」查看。",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Text2,
                )
                LazyColumn(modifier = Modifier.heightIn(max = 240.dp)) {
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
                                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (!supported) {
                                    Text("不是可下载的直链", style = MaterialTheme.typography.labelSmall, color = Ink.Text3)
                                }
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
