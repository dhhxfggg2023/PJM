pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // 不引入 JitPack（#2）：SevenZipJBinding 从未被使用，多余的仓库只会
        // 扩大依赖解析面与供应链风险，还拖慢构建。
    }
}

rootProject.name = "PJM"
// 源码守卫任务（checkArchitecture/checkClassSizes/checkUnifiedComponents/checkSourceEncoding/checkDesignTokens）
// 的实现与接线集中在 included build build-logic/；任务路径仍在 :app 下不变。
includeBuild("build-logic")

include(":app")
// Baseline Profile 生成器 + Macrobenchmark（O10）。
//
// ### 为什么必须是独立模块
// Macrobenchmark 的测试要跑在**独立进程**里，并依赖 `androidx.benchmark` 的
// 设备端库；把它放进 :app 的 androidTest 会让 benchmark 依赖进入正式包，
// 而 release 包需要 `profileable` 标记与禁用 debug 检查 —— 这些都不能污染 app 模块。
// 官方脚手架同样是 app + baselineprofile 两个模块。
include(":baselineprofile")

// Pure Kotlin/JVM domain primitives module (O17): protocol templates, token budgeting, mood parsing.
include(":core:domain")
