package com.starpick.app.ui.screen

import com.starpick.app.core.model.VodItem

/** 当前播放目标，与只用于浏览的源和线路分开。 */
internal data class PlayTarget(
    val item: VodItem,
    val groupIndex: Int,
    val episodeIndex: Int,
) {
    fun isLine(itemKey: String, line: Int): Boolean =
        item.key == itemKey && groupIndex == line

    fun episodeOn(itemKey: String, line: Int, episodeCount: Int): Int? =
        if (episodeCount > 0 && isLine(itemKey, line)) episodeIndex.coerceIn(0, episodeCount - 1) else null
}
