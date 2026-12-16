package com.starpick.app.core.model

import com.starpick.app.core.parser.StreamUrl
import java.net.URI

/**
 * Snapshot of the line displayed when the user entered download selection.
 * A late refresh of sources must not swap the source, line, or episode behind the user's selection.
 */
internal class EpisodeDownloadSelection private constructor(
    val item: VodItem,
    val lineIndex: Int,
    val lineName: String,
    val episodes: List<Episode>,
    val downloadableIndexes: Set<Int>,
) {
    val hasDownloadableEpisodes: Boolean get() = downloadableIndexes.isNotEmpty()

    fun taskKey(index: Int): String = DownloadTask.keyOf(item.sourceId, item.vodId, lineIndex, index)

    fun selectableIndexes(statusOf: (String) -> DownloadTask.Status?): Set<Int> =
        downloadableIndexes.filterTo(linkedSetOf()) { index ->
            when (statusOf(taskKey(index))) {
                null, DownloadTask.Status.FAILED -> true
                else -> false
            }
        }

    fun tasksFor(indexes: Collection<Int>, now: Long): List<DownloadTask> =
        indexes.distinct().sorted().filter { it in downloadableIndexes }.map { index ->
            val episode = episodes[index]
            DownloadTask(
                key = taskKey(index),
                title = item.title,
                cover = item.cover,
                sourceId = item.sourceId,
                vodId = item.vodId,
                lineIndex = lineIndex,
                episodeIndex = index,
                episodeName = episode.name,
                url = episode.url,
                status = DownloadTask.Status.QUEUED,
                createdAt = now,
            )
        }

    companion object {
        fun create(item: VodItem, lineIndex: Int, line: PlayGroup): EpisodeDownloadSelection? {
            if (item.sourceId.isBlank() || item.vodId.isBlank() || lineIndex < 0 || line.episodes.isEmpty()) return null
            val episodes = line.episodes.toList()
            val direct = episodes.indices.filterTo(mutableSetOf()) { index ->
                val uri = runCatching { URI(episodes[index].url) }.getOrNull()
                // Match the path, not a query parameter that merely mentions a media extension.
                uri?.host != null &&
                    (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) &&
                    StreamUrl.looksDirect(uri.rawPath.orEmpty())
            }
            return EpisodeDownloadSelection(item, lineIndex, line.from, episodes, direct)
        }
    }
}
