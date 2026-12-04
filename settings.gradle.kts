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
        // 不再引入 JitPack（#2）：SevenZipJBinding 从未被使用，
        // 多余的仓库会扩大依赖解析面与供应链风险，还拖慢构建。
    }
}

rootProject.name = "PJM"
include(":app")
