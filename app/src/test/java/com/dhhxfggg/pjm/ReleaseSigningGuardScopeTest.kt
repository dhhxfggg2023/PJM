package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 签名门禁只拦截真正的 Release 打包任务，绝不能把 testReleaseUnitTest 依赖的 packageReleaseResources 误判为打包。 */
class ReleaseSigningGuardScopeTest {
    @Test
    fun signingGateMatchesPackageReleaseButNotResourcesOrUnitTests() {
        val bg = File("build.gradle.kts").readText(Charsets.UTF_8)
        val guardBlock = bg.substringAfter("gradle.taskGraph.whenReady {").substringBefore("throw GradleException(")
        assertFalse(
            "禁止使用 task.name.startsWith(\"package\") 泛匹配，否则 packageReleaseResources 会让零签名单测失败",
            guardBlock.contains("startsWith(\"package\")"),
        )
        assertTrue("打包 APK/AAB 任务必须仍然精确命中门禁", guardBlock.contains("simpleName == \"packageRelease\"") && guardBlock.contains("simpleName == \"assembleRelease\""))

        // 模拟任务名判定逻辑
        fun isPackaged(name: String): Boolean =
            name == "packageRelease" ||
                name == "bundleRelease" ||
                name == "assembleRelease" ||
                name.startsWith("assembleRelease", ignoreCase = false) ||
                name.startsWith("bundleReleaseApk")
        assertTrue(isPackaged("packageRelease"))
        assertTrue(isPackaged("assembleRelease"))
        assertFalse("编译资源任务不是打包 APK", isPackaged("packageReleaseResources"))
        assertFalse("release 单测任务本身不需要签名证书", isPackaged("testReleaseUnitTest"))
    }
}
