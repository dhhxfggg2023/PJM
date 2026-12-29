package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** S25：UiText 属于纯领域模型，源码不得依赖 Compose 运行时或 UI 资源解析 */
class UiTextLayerPurityTest {
    @Test
    fun uiTextSourceHasNoComposeDependency() {
        val source = File("src/main/java/com/dhhxfggg/pjm/domain/util/UiText.kt").readText(Charsets.UTF_8)
        assertFalse("UiText 不得 import Compose 运行时", source.contains("import androidx.compose"))
        assertFalse("UiText 不得声明 @Composable 函数", source.contains("@Composable"))
        assertFalse("UiText 不得调用 stringResource", source.contains("stringResource("))
        assertTrue("UiText 仍须提供 Context 解析入口", source.contains("fun asString(context: Context)"))
    }
}
