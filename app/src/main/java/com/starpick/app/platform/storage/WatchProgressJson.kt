package com.starpick.app.platform.storage

import com.starpick.app.core.model.MatchAnchor
import com.starpick.app.core.model.WatchProgress
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun WatchProgress.toJson(): JsonObject = buildJsonObject {
    put("key", key)
    put("title", title)
    put("cover", cover)
    put("sourceId", sourceId)
    put("vodId", vodId)
    put("groupIndex", JsonPrimitive(groupIndex))
    put("episodeIndex", JsonPrimitive(episodeIndex))
    put("episodeName", episodeName)
    put("positionMs", JsonPrimitive(positionMs))
    put("durationMs", JsonPrimitive(durationMs))
    put("updatedAt", JsonPrimitive(updatedAt))
    doubanAnchor?.takeIf { it.doubanId.isNotBlank() }?.let { anchor ->
        put("doubanAnchor", buildJsonObject {
            put("id", anchor.doubanId)
            put("title", anchor.title)
            put("year", anchor.year)
            put("originalTitle", anchor.originalTitle)
            put("cover", anchor.cover)
        })
    }
}

internal fun JsonObject.toProgress(): WatchProgress = WatchProgress(
    key = str("key"),
    title = str("title"),
    cover = str("cover"),
    sourceId = str("sourceId"),
    vodId = str("vodId"),
    groupIndex = int("groupIndex"),
    episodeIndex = int("episodeIndex"),
    episodeName = str("episodeName"),
    positionMs = long("positionMs"),
    durationMs = long("durationMs"),
    updatedAt = long("updatedAt"),
    doubanAnchor = (get("doubanAnchor") as? JsonObject)?.let { anchor ->
        anchor.str("id").takeIf(String::isNotBlank)?.let { id ->
            MatchAnchor(
                title = anchor.str("title").ifBlank { str("title") },
                year = anchor.str("year"),
                originalTitle = anchor.str("originalTitle"),
                doubanId = id,
                cover = anchor.str("cover"),
            )
        }
    },
)

private fun JsonObject.str(key: String): String =
    (get(key) as? JsonPrimitive)?.takeUnless { it === JsonNull }?.content.orEmpty()

private fun JsonObject.long(key: String): Long = str(key).toLongOrNull() ?: 0L
private fun JsonObject.int(key: String): Int = str(key).toIntOrNull() ?: 0
