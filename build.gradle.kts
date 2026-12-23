import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    // Baseline Profile 生成器模块（:baselineprofile）用的两个插件。
    // 必须在根声明 apply false：子模块再用 alias 引用时就能复用同一份
    // 已解析的插件 classpath，不会出现「已在 classpath 上、版本无法校验」。
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
    // 覆盖率报告（#265）：量化「哪些模块真的被测到」。
    // 用 Gradle 内置的 jacoco 插件（AGP 的 testCoverage DSL 在 AGP 9 里对单测
    // 变体的支持有限，内置插件更直接、也不依赖 AGP 的版本行为）。
    jacoco
    // 不声明 android.library 插件（#8）：工程没有 library 模块，
    // 多余的插件声明只会在每次构建时多解析一次插件。
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.ktlint) apply false
}

// 确保包含 Google 和 Maven Central 仓库
allprojects {
    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
}
