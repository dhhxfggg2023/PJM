package com.dhhxfggg.pjm.baselineprofile

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 冷启动与滚动基准：把「Profile 到底有没有用」变成可复现的数字。
 *
 * ### 为什么需要它
 * 没有基准时，「加了 Baseline Profile 所以更快」只是一句主张：
 * 系统本就会在几次启动后自己编译热点，手感和数字都分不出差别。
 * 这里用 [CompilationMode.None]（完全不 AOT，模拟最坏情况）与默认模式对比，
 * 才能量化 Profile 带来的收益。
 *
 * ### 怎么读结果
 * 跑 `:baselineprofile:connectedBenchmarkAndroidTest`，在
 * `baselineprofile/build/outputs/` 下看 JSON：
 * `frameDurationCpuMs` 的 P50/P90 与 `timeToInitialDisplayMs`。
 * 同一台机器前后两次跑同一用例即可对比，**不要跨机型比绝对值**。
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class StartupBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    /** 冷启动：从进程未启动到首帧显示 */
    @Test
    fun startupCold() =
        rule.measureRepeated(
            packageName = PACKAGE_NAME,
            metrics = listOf(StartupTimingMetric()),
            // 每次测量都杀掉进程重开：不清进程测的是热启动，数字会好看但没意义
            startupMode = StartupMode.COLD,
            iterations = ITERATIONS,
            compilationMode = CompilationMode.DEFAULT,
            setupBlock = { pressHome() },
        ) {
            startActivityAndWait()
        }

    /** 冷启动 + 无 AOT：与 [startupCold] 对比，即为 Profile 的真实收益 */
    @Test
    fun startupColdWithoutCompilation() =
        rule.measureRepeated(
            packageName = PACKAGE_NAME,
            metrics = listOf(StartupTimingMetric()),
            startupMode = StartupMode.COLD,
            iterations = ITERATIONS,
            compilationMode = CompilationMode.None(),
            setupBlock = { pressHome() },
        ) {
            startActivityAndWait()
        }

    /** 首屏滚动：看帧时长，掉帧会直接体现在 P90 */
    @Test
    fun scrollHomeList() =
        rule.measureRepeated(
            packageName = PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric()),
            iterations = ITERATIONS,
            compilationMode = CompilationMode.DEFAULT,
            setupBlock = {
                pressHome()
                startActivityAndWait()
                device.wait(Until.hasObject(By.pkg(PACKAGE_NAME).depth(0)), 5_000)
            },
        ) {
            val centerX = device.displayWidth / 2
            val upperY = (device.displayHeight * 0.30f).toInt()
            val lowerY = (device.displayHeight * 0.70f).toInt()
            repeat(3) {
                runCatching { device.swipe(centerX, lowerY, centerX, upperY, SWIPE_STEPS) }
                device.waitForIdle()
            }
        }

    private companion object {
        const val PACKAGE_NAME = "com.dhhxfggg.pjm"

        /** 迭代次数：3 次在真机上约 1 分钟，够看出量级又不至于让门禁太慢 */
        const val ITERATIONS = 3

        /** 一次滑动的中间步数 */
        const val SWIPE_STEPS = 20
    }
}
