/*
 * PJM 调色板：浅色 / 深色两套 Material3 色槽，外加主页分类预设色。
 *
 * 色值成对给出 —— `xxx` 与 `onXxx` 是「正面色 / 其上文字色」的配套关系，
 * 混用会出现浅底浅字。两套配色按同一色相推导深浅两档，切换明暗时观感连续。
 */
package com.dhhxfggg.pjm.ui.theme

import androidx.compose.ui.graphics.Color

// ==================== 主色：晴空蓝 / 青绿 / 萌粉 ====================
// 浅色档
val PrimaryLight = Color(0xFF0089E0) // 晴空亮蓝
val OnPrimaryLight = Color(0xFFFFFFFF)
val PrimaryContainerLight = Color(0xFFD3ECFF) // 淡蓝气泡
val OnPrimaryContainerLight = Color(0xFF003550)

val SecondaryLight = Color(0xFF00A6A6) // 清新青
val OnSecondaryLight = Color(0xFFFFFFFF)
val SecondaryContainerLight = Color(0xFFB9F3F0)
val OnSecondaryContainerLight = Color(0xFF00332F)

val TertiaryLight = Color(0xFFFF4F81) // 萌粉点缀
val OnTertiaryLight = Color(0xFFFFFFFF)
val TertiaryContainerLight = Color(0xFFFFD9E3)
val OnTertiaryContainerLight = Color(0xFF3F0015)

// 深色档：深蓝夜空底，主色同族提亮
val PrimaryDark = Color(0xFF74C6FF)
val OnPrimaryDark = Color(0xFF003354)
val PrimaryContainerDark = Color(0xFF0D4E77)
val OnPrimaryContainerDark = Color(0xFFC8E9FF)

val SecondaryDark = Color(0xFF5FDADA)
val OnSecondaryDark = Color(0xFF003A38)
val SecondaryContainerDark = Color(0xFF005151)
val OnSecondaryContainerDark = Color(0xFFB7F3F0)

val TertiaryDark = Color(0xFFFF94B6)
val OnTertiaryDark = Color(0xFF5E0032)
val TertiaryContainerDark = Color(0xFF8B2450)
val OnTertiaryContainerDark = Color(0xFFFFD9E3)

// ==================== 背景与表面：浅色近白偏蓝，深色深蓝夜空 ====================
val BackgroundLight = Color(0xFFFBFDFF)
val SurfaceLight = Color(0xFFFBFDFF)
val OnBackgroundLight = Color(0xFF1B2A38)
val OnSurfaceLight = Color(0xFF1B2A38)
val SurfaceVariantLight = Color(0xFFEAF3FA)
val OnSurfaceVariantLight = Color(0xFF546E7E)
val OutlineLight = Color(0xFF7FA6BC)
val OutlineVariantLight = Color(0xFFC7E2F2)
val InverseSurfaceLight = Color(0xFF2F4A63)
val InverseOnSurfaceLight = Color(0xFFF0F7FD)
val InversePrimaryLight = Color(0xFF74C6FF)

val BackgroundDark = Color(0xFF0B1420)
val SurfaceDark = Color(0xFF0B1420)
val OnBackgroundDark = Color(0xFFE2ECF6)
val OnSurfaceDark = Color(0xFFE2ECF6)
val SurfaceVariantDark = Color(0xFF405A6E)
val OnSurfaceVariantDark = Color(0xFFB6CDE0)
val OutlineDark = Color(0xFF7E97AA)
val OutlineVariantDark = Color(0xFF41586B)
val InverseSurfaceDark = Color(0xFFE2ECF6)
val InverseOnSurfaceDark = Color(0xFF2A3A49)
val InversePrimaryDark = Color(0xFF0063A6)

// ==================== Surface Container：随层级递进抬升的表面色 ====================
val SurfaceContainerLowestLight = Color(0xFFFFFFFF)
val SurfaceContainerLowLight = Color(0xFFF7FBFF)
val SurfaceContainerLight = Color(0xFFF0F8FF)
val SurfaceContainerHighLight = Color(0xFFE8F3FC)
val SurfaceContainerHighestLight = Color(0xFFE0EDF8)

val SurfaceContainerLowestDark = Color(0xFF081019)
val SurfaceContainerLowDark = Color(0xFF131E2A)
val SurfaceContainerDark = Color(0xFF172330)
val SurfaceContainerHighDark = Color(0xFF22303E)
val SurfaceContainerHighestDark = Color(0xFF2D3B4A)

// ==================== 错误色：沿用 Material 标准语义色 ====================
val ErrorLight = Color(0xFFBA1A1A)
val OnErrorLight = Color(0xFFFFFFFF)
val ErrorContainerLight = Color(0xFFFFDAD6)
val OnErrorContainerLight = Color(0xFF410002)

val ErrorDark = Color(0xFFFFB4AB)
val OnErrorDark = Color(0xFF690005)
val ErrorContainerDark = Color(0xFF93000A)
val OnErrorContainerDark = Color(0xFFFFDAD6)

// ==================== 分类预设色：主页分类卡与存储条按类别取色 ====================
val PresetBiliPink = Color(0xFFFB7299) // B站 品牌粉
val PresetSage = Color(0xFF7FB6B6) // 清新薄荷
val PresetDustyBlue = Color(0xFF5FA8E8) // 天蓝
val PresetForest = Color(0xFF2EC4A6) // 青绿
val PresetAmber = Color(0xFFFFA14E) // 蜜橙
val PresetRose = Color(0xFFFF6B9C) // 粉红
val PresetLavender = Color(0xFFB48CE0) // 淡紫
val PresetCharcoal = Color(0xFF3A4757) // 深蓝灰
val PresetCloud = Color(0xFFF2F9FF) // 云白
