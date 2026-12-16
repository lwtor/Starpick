package com.starpick.app.core.model

internal enum class OfflineTab(val label: String) {
    COMPLETE("已完成"), ACTIVE("进行中"), FAILED("失败");

    fun includes(task: DownloadTask): Boolean = when (this) {
        COMPLETE -> task.status == DownloadTask.Status.DONE
        ACTIVE -> task.status == DownloadTask.Status.QUEUED || task.status == DownloadTask.Status.DOWNLOADING
        FAILED -> task.status == DownloadTask.Status.FAILED
    }
}

internal data class OfflineTitleGroup(
    val sourceId: String,
    val vodId: String,
    val tasks: List<DownloadTask>,
) {
    val key: String get() = "${sourceId.length}:$sourceId$vodId"
    val title: String get() = tasks.first().title
    val cover: String get() = tasks.firstNotNullOfOrNull { it.cover.takeIf(String::isNotBlank) }.orEmpty()
}

internal fun groupOfflineTitles(tasks: List<DownloadTask>, tab: OfflineTab): List<OfflineTitleGroup> =
    tasks.asSequence()
        .filter(tab::includes)
        .sortedByDescending { it.createdAt }
        // 同名电影、不同内容源不能凭片名合并；同一源同一影片的线路放在同一张卡片。
        .groupBy { it.sourceId to it.vodId }
        .map { (id, entries) ->
            OfflineTitleGroup(
                sourceId = id.first,
                vodId = id.second,
                tasks = entries.sortedWith(compareBy(DownloadTask::episodeIndex, DownloadTask::lineIndex)),
            )
        }
