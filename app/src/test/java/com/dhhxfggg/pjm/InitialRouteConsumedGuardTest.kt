package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 一次性导航事件必须真的被消费。
 *
 * ### 防的是什么
 * `AppNavHost` 的 `pendingRoute` 是一次性事件：导航到之后要把它清空。
 * 这个清空动作通过 `onPendingRouteConsumed` 回调交给调用方 —— 而它有默认值 `{}`，
 * 所以「忘了传」不会编译报错，只会安静地失效：
 *
 *  - 第一次用快捷方式/分享进来：正常跳转；
 *  - 第二次用**同一条**路由：`StateFlow` 对相同值不发新值，`LaunchedEffect` 不重启，
 *    界面停在原地 —— 用户看到的是「点了没反应」。
 *
 * 两个文件都可能是漏点（Activity 持有 flow、Root 负责转交），所以两处一起守。
 *
 * ### 为什么是源码守卫
 * 这条链路要真实的 Activity + NavHost 才能跑，Robolectric 里可以起，但为了
 * 「有没有传一个回调」去驱动整条导航栈，代价与收益不成比例。
 */
class InitialRouteConsumedGuardTest {
    private fun source(path: String): String {
        val file = File(path)
        assertTrue("找不到被守卫的源文件：${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun navHostGetsTheConsumedCallback() {
        val root = source("src/main/java/com/dhhxfggg/pjm/MainActivityRoot.kt")
        assertTrue(
            "AppNavHost 必须收到 onPendingRouteConsumed，否则一次性导航事件永远不会被清空",
            root.contains("onPendingRouteConsumed = onInitialRouteConsumed"),
        )
    }

    @Test
    fun activityActuallyClearsTheFlow() {
        val activity = source("src/main/java/com/dhhxfggg/pjm/MainActivity.kt")
        assertTrue(
            "消费回调必须真的把 initialRoute 清空（写成 {} 等于没传）",
            activity.contains("onInitialRouteConsumed = { initialRoute.value = null }"),
        )
    }
}
