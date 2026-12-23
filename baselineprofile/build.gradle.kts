plugins {
    alias(libs.plugins.android.test)
    // 这个插件在**测试模块**上注册「本模块能为哪个变体生成 profile」的
    // consumable 变体；:app 只用 `baselineProfile(project(":baselineprofile"))` 消费它。
    // 两边都要应用：:app 侧提供 generate*/copy*Into* 任务，测试模块侧提供变体。
    alias(libs.plugins.androidx.baselineprofile)
}

// Baseline Profile 生成器 + Macrobenchmark（O10）。
//
// ### 这个模块产出的两样东西
// 1. `app/src/main/baseline-prof.txt` 的**可复现生成方式**：
//    `:baselineprofile:generateBaselineProfile` 会驱动真机/模拟器跑一遍关键路径，
//    把真正被执行的类与方法记成 ART profile。手写清单只能靠猜，生成物才是实测。
// 2. 冷启动 / 列表滚动类 Macrobenchmark：`benchmark-profileinstaller` 保证每轮
//    条件一致，否则「变快了」可能只是系统预热带来的假象。
//
// ### 为什么是 com.android.test 模块
// 它是「只含测试代码、安装到设备上单独运行」的模块类型：
//  - 不产出 APK 给用户，benchmark 依赖不进正式包；
//  - `targetProjectPath = ":app"` 直接驱动被测应用，共享它的构建类型与签名。
//
// ### 不声明 kotlin-android 插件
// AGP 9 起内置 Kotlin 支持（:app 也不再声明它）；再加一个会让构建直接失败：
// 「The 'org.jetbrains.kotlin.android' plugin is no longer required since AGP 9.0」。
//
// ### 本机约束
// 只有在 `emulator-5554` 在线时才实跑生成；模块本身**必须能编译**，
// 这样 CI / 其他机器上也能一条命令生成，不依赖本机是否开着模拟器。
android {
    namespace = "com.dhhxfggg.pjm.baselineprofile"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        // Macrobenchmark 的帧时序读取要 API 23+，profileinstaller 的 shell 接口更稳的是 28+
        minSdk = 28
        targetSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    targetProjectPath = ":app"
}

dependencies {
    // MacrobenchmarkRule 与 FrameTiming/StartupTiming 指标来自 macro-junit4；
    // profileinstaller 由它内部驱动，不需要单独声明（也没有 benchmark-profileinstaller 这个构件）。
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
}
