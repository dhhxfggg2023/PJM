package com.dhhxfggg.pjm.ui.viewmodel

import androidx.compose.runtime.Immutable
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetManager
import java.io.File

/**
 * 发现页可以消费的条目类型。
 */
@Immutable
sealed class DiscoveryItem {
    abstract val displayId: Long
    abstract val entity: FileEntity
    abstract val file: File

    data class Image(
        override val displayId: Long,
        override val file: File,
        override val entity: FileEntity,
    ) : DiscoveryItem()

    data class Video(
        override val displayId: Long,
        override val file: File,
        override val entity: FileEntity,
    ) : DiscoveryItem()

    data class Audio(
        override val displayId: Long,
        override val file: File,
        override val entity: FileEntity,
    ) : DiscoveryItem()
}

/**
 * 发现模式。
 */
enum class DiscoveryMode(
    val value: String,
) {
    BILI_VIDEOS(CabinetManager.CAT_BILI_VIDEOS),
    IMAGES(CabinetManager.CAT_IMAGES),
    VIDEOS(CabinetManager.CAT_VIDEOS),
    AUDIOS(CabinetManager.CAT_AUDIOS),
}

/**
 * 发现页的界面状态。
 */
@Immutable
data class DiscoveryUiState(
    val items: List<DiscoveryItem> = emptyList(),
    val mode: DiscoveryMode = DiscoveryMode.BILI_VIDEOS,
    val isLoading: Boolean = false,
    /** 音频没有内嵌封面时，随机抽一张图片当封面（相对 pjm_vault 的路径） */
    val audioCoverPath: String? = null,
)
