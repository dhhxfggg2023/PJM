package com.dhhxfggg.pjm.domain.util

/**
 * 资源柜的资产分类常量，纯逻辑、无 Android 依赖。
 *
 * 分类键同时是 FileEntity.category 与磁盘目录名；显示名与图标由各 Screen 负责映射。
 */
object CabinetCategories {
    const val CAT_PJM = "pjm"
    const val CAT_BILI_VIDEOS = "bili_videos"
    const val CAT_IMAGES = "images"
    const val CAT_VIDEOS = "videos"
    const val CAT_AUDIOS = "audios"

    /** 纯文本、日志、代码等可阅读文件，主界面单列一类并配小说式阅读器 */
    const val CAT_TEXTS = "texts"
    const val CAT_OTHERS = "others"

    /** 全部分类（顺序即主界面/封面的展示顺序） */
    val CATEGORIES =
        listOf(
            CAT_IMAGES,
            CAT_VIDEOS,
            CAT_TEXTS,
            CAT_AUDIOS,
            CAT_BILI_VIDEOS,
            // 加密容器排在所有常规分类（含「其他」）之后
            CAT_OTHERS,
            CAT_PJM,
        )
}
