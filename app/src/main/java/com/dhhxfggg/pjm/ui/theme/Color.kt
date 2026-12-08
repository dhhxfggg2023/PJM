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
// 晴空亮蓝。**不能再提亮**：这一档同时承担两种角色 ——
// 白字压在它上面（按钮、底栏选中胶囊）与它作为正文压在浅底上（链接、图标）。
// 实测 #0089E0 两个方向都不够：白字 3.71:1、作正文 3.64:1，都低于 WCAG AA 的 4.5:1。
// 当前值把两个方向分别拉到 4.95:1 / 4.86:1。
val PrimaryLight = Color(0xFF0074BE)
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

// 描边色：按钮边框、输入框边界都取它。
//
// **浅色档必须够深**：WCAG 1.4.11 要求「能标识控件边界」的线至少 3:1。
// 旧值 #7FA6BC 压在页面底 #FBFDFF 上只有 2.55:1 —— 这就是「描边按钮看起来
// 像一段普通文字」的直接原因：边框淡到几乎不存在，只有文字颜色在提示可点。
// 当前值实测 3.46:1。（深色档 #7E97AA 原本就有 6.07:1，不需要改。）
val OutlineLight = Color(0xFF6C8DA0)
val OutlineVariantLight = Color(0xFFC7E2F2)

// 控件边界专用档位：**看得见，但不抢眼**。
//
// 项目里「控件边界」此前没有中间档，只有两个极端：
// - `outline`（#6C8DA0，3.46:1）—— 中性灰、饱和极低（HSL 0.21），
//   夹在饱和 1.00 的晴空蓝界面里就是「一块灰」，这是「边框不合群」的直接原因；
// - `outlineVariant`（#C7E2F2，1.32:1）—— 太淡，淡到框会碎成几段看不见的线。
//
// 所以补这一档：**取主色系（蓝），把明度压到刚好达 3:1**。
// 实测 3.14:1（卡片底）/ 2.97:1（弹窗底）。深色取 #6F8697，4.19:1。
//
// 三档语义从此清晰，不再有第四档：
// - 控件边界 → `controlOutline`（这一档）
// - 状态指示（选中/聚焦/错误）→ `primary` / `error` 全饱和
// - 分隔线、卡片轮廓、代码块 → `outlineVariant`（本该低对比）
val ControlOutlineLight = Color(0xFF6396B6)
val ControlOutlineDark = Color(0xFF6F8697)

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

// ==================== 实心危险按钮专用：红底 + 白字 ====================
//
// ### 为什么不能复用 error / onError
// Material3 的 `error` / `onError` 这一对是给**文字与图标**用的：
// 深色方案里 `error` 是 #FFB4AB（浅珊瑚）、`onError` 是 #690005（近黑红），
// 这样「浅红字压深底」才读得清。
//
// 但危险确认按钮需要的是**实心红底**。把 `error` 当容器色用，深色主题下
// 会渲染成一块**淡粉色按钮配近黑色文字** —— 既不像危险操作，观感也很怪
// （用户原话：「按钮文本和它的背景色都很深……比如说黑色和红色」）。
//
// 所以单独定义一对：真正的红 + 白字，两套主题都成立。
// 这是**控件语义色**，不是文本色，M3 的色槽里没有对应项，只能显式给值。
//
// 实测（白字压在红底上 / 红底与页面底的分离度）：
// - 浅色 #B3261E：6.54:1 / 6.41:1
// - 深色 #D32F2F：4.98:1 / 3.72:1
val DangerRedLight = Color(0xFFB3261E)
val DangerRedDark = Color(0xFFD32F2F)
val OnDangerRed = Color(0xFFFFFFFF)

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
