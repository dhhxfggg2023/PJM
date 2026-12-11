package com.dhhxfggg.pjm.debug

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * release 变体的空实现。
 *
 * ### 为什么这里什么都没有，而不是 `if (BuildConfig.DEBUG)` 包一层
 * 本项目的正式包**不该带**「一键灌示例数据」这段能力与那些示例素材。
 * 用同一签名在两个变体里各放一份实现，编译期就决定了包里有什么：
 * release 产物里既没有 `DebugSampleSeeder`，也没有 `assets/samples/`。
 * 运行期开关做不到这一点 —— 代码和素材都还在包里。
 *
 * 这个文件存在的唯一原因是让调用点（设置页）在两种变体下都能编译。
 */
@Composable
@Suppress("UNUSED_PARAMETER")
fun DebugSeedEntry(modifier: Modifier = Modifier) {
    // 正式版不显示任何入口
}
