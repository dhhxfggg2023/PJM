package com.dhhxfggg.pjm.domain.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 加密容器命名规范工具，纯逻辑、无 Android 依赖，可直接单测。
 *
 * 规范形式为 `前缀_yyyyMMdd_HHmmss.pjm.N`，时间戳可读，分卷号 N 从 1 起。
 * [legacyToCanonicalName] 负责把不符合该形式的既有命名（13 位毫秒时间戳、缺省数字后缀）迁到该形式。
 */
object CabinetNaming {
    /** 既有命名中的 13 位毫秒时间戳片段（如 Export_1767225600000） */
    private val LEGACY_MILLIS_NAME = Regex("^(.*)_(\\d{13})$")

    /** 分卷后缀：`主体.pjm.N` */
    private val VOLUME_SUFFIX = Regex("^(.*)\\.pjm\\.(\\d+)$")

    /**
     * 命名专用的固定区域设置：强制公历 + ASCII 数字。
     *
     * 不能直接用 [Locale.getDefault]：泰语（th-TH）默认是佛历，年份会变成 2569；
     * 部分区域还会输出非 ASCII 数字。命名时间戳是**机器标识**，一旦随区域变化：
     *  1. 文件名跨设备不可互换，别人解不开你的容器；
     *  2. 与 [LEGACY_MILLIS_NAME] 等只认数字的正则天然不匹配。
     * 显示用的时间格式化仍应使用系统区域，这里只约束文件命名。
     */
    private val NAMING_LOCALE: Locale = Locale.ROOT

    /** 当前时间的可读命名时间戳（yyyyMMdd_HHmmssSSS），容器命名统一使用 */
    fun readableTimestamp(): String = formatReadable(System.currentTimeMillis())

    /**
     * 毫秒转可读命名时间戳，精度必须到毫秒（`yyyyMMdd_HHmmssSSS`）。
     *
     * 只到秒时，同一秒内的两次导出或打包会算出相同容器名，后者覆盖前者，
     * 且数据库 relativePath 唯一会让两行塌缩成一行，前一次的产物静默消失。
     */
    fun formatReadable(millis: Long): String = SimpleDateFormat("yyyyMMdd_HHmmssSSS", NAMING_LOCALE).format(Date(millis))

    /**
     * 旧式容器名转换为规范名 `前缀_yyyyMMdd_HHmmss.pjm.N`。
     *
     * @return 规范名；已是规范名时返回原名；非 PJM 容器返回 null
     */
    fun legacyToCanonicalName(name: String): String? {
        val volume: Int?
        val body: String
        val volMatch = VOLUME_SUFFIX.matchEntire(name)
        if (volMatch != null) {
            body = volMatch.groupValues[1]
            volume = volMatch.groupValues[2].toIntOrNull() ?: return null
        } else if (name.endsWith(".pjm")) {
            body = name.removeSuffix(".pjm")
            volume = null
        } else {
            return null
        }

        // 主体尾部是 13 位毫秒时间戳时换算为可读时间，其余部分原样保留
        val timeMatch = LEGACY_MILLIS_NAME.matchEntire(body)
        val newBody =
            if (timeMatch != null) {
                val prefix = timeMatch.groupValues[1]
                val millis = timeMatch.groupValues[2].toLongOrNull()
                if (millis == null) body else "${prefix}_${formatReadable(millis)}"
            } else {
                body
            }

        // 缺省分卷号时补全为 .pjm.1，保证所有容器名同形
        return if (volume == null) "$newBody.pjm.1" else "$newBody.pjm.$volume"
    }
}
