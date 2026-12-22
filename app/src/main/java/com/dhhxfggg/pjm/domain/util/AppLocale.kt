package com.dhhxfggg.pjm.domain.util

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * 应用内语言：把设置里的语言代码翻译成真正生效的 locale。
 *
 * 只保存用户选择（[SettingKeys.APP_LANGUAGE]），具体生效分两条路：
 * - API 33+：交给系统 [LocaleManager]，系统会自动持久化并同步到系统设置页；
 * - API 32-：用 [withAppLocale] 包一层 Context，靠 Compose 配置重组即时生效。
 *
 * `system` 表示跟随系统：不覆盖 locale，也不写 LocaleManager。
 */
object AppLocale {
    const val SYSTEM = "system"
    const val ZH_CN = "zh-CN"
    const val EN = "en"

    /** 支持的应用内语言选项（system 跟随系统） */
    val options: List<String> = listOf(SYSTEM, ZH_CN, EN)

    /** 把设置值翻译成 Locale；system 或未知值返回 null（跟随系统） */
    fun localeFor(code: String?): Locale? =
        when (code) {
            ZH_CN -> Locale.SIMPLIFIED_CHINESE
            EN -> Locale.ENGLISH
            else -> null
        }

    /** 当前应用语言是否由用户显式指定（而非跟随系统） */
    fun isExplicit(code: String?): Boolean = localeFor(code) != null

    /**
     * API 33+：把选择写进系统 LocaleManager。空 locale 表示跟随系统。
     * 系统会重建 Activity 并自动落盘；调用需在主线程。
     */
    fun applyToSystem(
        context: Context,
        code: String?,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val manager = context.getSystemService(LocaleManager::class.java) ?: return
        val locale = localeFor(code)
        manager.applicationLocales =
            if (locale == null) LocaleList.getEmptyLocaleList() else LocaleList(locale)
    }

    /**
     * 为低版本（API 32-）生成带目标 locale 的 Context。
     * API 33+ 由系统接管，直接返回原 Context。
     */
    fun withAppLocale(
        context: Context,
        code: String?,
    ): Context {
        val locale = localeFor(code) ?: return context
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return context
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        return context.createConfigurationContext(config)
    }
}
