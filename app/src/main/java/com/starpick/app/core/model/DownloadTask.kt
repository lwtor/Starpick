package com.starpick.app.core.model

/**
 * 一条离线下载任务，粒度是「某一集的某一线路」。
 *
 * 纯 Kotlin，不含 Android 依赖，将来可随 core 一起搬进 KMP commonMain。
 * 进度用 done/total 两个整数而不是百分比：下载中分片数可能随源站更新变化，
 * 整数更好收敛，也不需要浮点序列化。
 */
data class DownloadTask(
    /** 稳定键：sourceId:vodId:lineIndex:episodeIndex，保证同一集只有一条任务。 */
    val key: String,
    val title: String,
    val cover: String,
    val sourceId: String,
    val vodId: String,
    val lineIndex: Int,
    val episodeIndex: Int,
    val episodeName: String,
    /** 该集播放地址；HLS 为主，直链也支持。 */
    val url: String,
    val status: Status,
    /** 分片总数；直链按 1 算。解析失败前为 0。 */
    val total: Int = 0,
    val done: Int = 0,
    val error: String = "",
    val createdAt: Long = 0L,
) {
    enum class Status { QUEUED, DOWNLOADING, DONE, FAILED }

    val isFinished: Boolean get() = status == Status.DONE || status == Status.FAILED

    companion object {
        fun keyOf(sourceId: String, vodId: String, line: Int, episode: Int): String =
            "$sourceId:$vodId:$line:$episode"
    }
}
