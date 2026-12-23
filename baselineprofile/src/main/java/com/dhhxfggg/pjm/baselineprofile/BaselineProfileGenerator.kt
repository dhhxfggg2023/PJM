package com.dhhxfggg.pjm.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline Profile 生成器：把**真实走过的关键路径**记成 ART profile。
 *
 * ### 为什么必须实测生成，而不是手写清单
 * 手写 `baseline-prof.txt` 只能靠猜「哪些类会被加载」。猜多了包体变大、猜少了
 * 关键路径没被覆盖；而生成器记录的是本次运行**真正执行到**的类与方法，
 * 也能带上方法里的热点分支（HOT 级别），比手写清单准确得多。
 *
 * ### 覆盖哪几条路径
 * 1. 冷启动到首屏（`startActivityAndWait`）；
 * 2. 首屏上下滑动（列表项复用、缩略图解码）；
 * 3. 进入设置页再返回（导航、设置项组合）。
 *
 * 这三条覆盖了用户打开应用后最先发生的事；聊天、阅读器等重路径需要外部数据，
 * 留在后续增补（见 README 的 baseline profile 说明）。
 *
 * ### 为什么滑动用 `swipe` 而不是 UiObject2.scroll
 * uiautomator 2.4 的 `UiObject2` 已没有 `scrollForward/scrollBackward`，
 * 而 `scroll(Direction, …)` 需要先按可滚动语义查到容器 —— 首页在数据为空时
 * 可能根本没有可滚动容器。直接对屏幕做 swipe 不依赖任何控件查找，
 * 生成 Profile 时**少走一步也不会让整次生成失败**。
 *
 * ### 为什么每一步都容忍失败
 * 生成器在**不同机型/不同数据状态**上跑：新装的模拟器里没有文件、没有会话，
 * 某些入口点不出来是正常的。断言失败会让整次生成作废，
 * 而少走一步的 profile 仍然是有效产物（比什么都没有强）。
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() {
        rule.collect(packageName = PACKAGE_NAME, includeInStartupProfile = true) {
            val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            // 1) 冷启动到首屏：覆盖 Application 初始化、Hilt 注入、首屏组合
            pressHome()
            startActivityAndWait()
            device.waitForIdle()

            // 2) 首屏上下滑动 3 轮：列表项复用与缩略图解码的主路径
            swipeVertically(device)

            // 3) 进入设置页再返回：导航、设置项组合、返回处理
            runCatching {
                device
                    .findObject(By.desc("设置"))
                    ?.click()
                device.wait(Until.hasObject(By.pkg(PACKAGE_NAME).depth(0)), 2_000)
                device.waitForIdle()
                device.pressBack()
                device.waitForIdle()
            }
            // 设置页里也滑一下：设置项很多，首屏外的分区同样值得进 Profile
            swipeVertically(device)
        }
    }

    /** 在屏幕中部上下滑动若干轮；不依赖任何控件查找，数据为空时也不会抛 */
    private fun swipeVertically(device: UiDevice) {
        val width = device.displayWidth
        val height = device.displayHeight
        val centerX = width / 2
        val upperY = (height * 0.30f).toInt()
        val lowerY = (height * 0.70f).toInt()
        repeat(3) {
            runCatching { device.swipe(centerX, lowerY, centerX, upperY, SWIPE_STEPS) }
            device.waitForIdle()
            runCatching { device.swipe(centerX, upperY, centerX, lowerY, SWIPE_STEPS) }
            device.waitForIdle()
        }
    }

    private companion object {
        /** 被测应用包名（与 app/build.gradle.kts 的 applicationId 一致） */
        const val PACKAGE_NAME = "com.dhhxfggg.pjm"

        /** 一次滑动的中间步数：太小吃不满滚动惯性，太大又慢 */
        const val SWIPE_STEPS = 20
    }
}
