package com.dhhxfggg.pjm.ui.component

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import android.os.PersistableBundle

/** 构造标记为敏感内容的剪贴板数据，阻止 Android 13+ 系统剪贴板预览直接展示明文；低版本忽略无副作用。 */
internal fun buildSensitiveClipData(
    label: String,
    text: String,
): ClipData {
    val clip = ClipData.newPlainText(label, text)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val extras = clip.description.extras ?: PersistableBundle()
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        clip.description.extras = extras
    }
    return clip
}
