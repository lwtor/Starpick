package com.starpick.app.core.model

internal val DownloadTask.isActiveDownload: Boolean
    get() = status == DownloadTask.Status.QUEUED || status == DownloadTask.Status.DOWNLOADING

internal data class OfflineTitleGroup(
    val sourceId: String,
    val vodId: String,
    val tasks: List<DownloadTask>,
) {
    val key: String get() = "${sourceId.length}:$sourceId$vodId"
    val title: String get() = tasks.first().title
    val cover: String get() = tasks.firstNotNullOfOrNull { it.cover.takeIf(String::isNotBlank) }.orEmpty()
}

internal fun groupOfflineTitles(tasks: List<DownloadTask>): List<OfflineTitleGroup> =
    tasks.asSequence()
        // 排队、下载、失败和完成只更新同一条记录，不改变影片或集数的位置。
        .sortedWith(compareByDescending(DownloadTask::createdAt).thenBy(DownloadTask::key))
        // 同名电影、不同内容源不能凭片名合并；同一源同一影片的线路放在同一张卡片。
        .groupBy { it.sourceId to it.vodId }
        .map { (id, entries) ->
            OfflineTitleGroup(
                sourceId = id.first,
                vodId = id.second,
                tasks = entries.sortedWith(compareBy(DownloadTask::episodeIndex, DownloadTask::lineIndex, DownloadTask::key)),
            )
        }
