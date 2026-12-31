package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * M4 §6.2：jsoup 只许离线解析，严禁 `Jsoup.connect` / `Jsoup.newSession`。
 * 所有网络出口必须是 SandboxHttpFetcher / HostCapabilityBus 的 `http.requestToHandle`。
 */
class JsoupNetworkGuardTest {
    private fun productionSources(): List<File> =
        File("src/main/java")
            .walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") }
            .toList()

    @Test
    fun productionCodeNeverCallsJsoupNetworkEntryPoints() {
        val sources = productionSources()
        assertTrue("应当扫描到生产源码", sources.isNotEmpty())
        val violations =
            sources.flatMap { file ->
                val lines = file.readText(Charsets.UTF_8).lines()
                lines.mapIndexedNotNull { index, line ->
                    val trimmed = line.trimStart()
                    val isComment = trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")
                    val code = line.substringBefore("//")
                    val hit = !isComment && Regex("Jsoup\\s*\\.\\s*(connect|newSession|newRequest)").containsMatchIn(code)
                    if (hit) "${file.name}:${index + 1}: ${line.trim()}" else null
                }
            }
        assertTrue("生产代码禁止联网的 Jsoup 入口：$violations", violations.isEmpty())
    }

    @Test
    fun jsoupIsDeclaredInVersionCatalogAndOnlyUsedForOfflineParse() {
        val catalog = File("../gradle/libs.versions.toml").readText(Charsets.UTF_8)
        assertTrue("libs.versions.toml 必须声明 jsoup 版本", Regex("(?m)^\\s*jsoup\\s*=\\s*\"").containsMatchIn(catalog))
        assertTrue("libs.versions.toml 必须声明 jsoup 库条目", Regex("(?m)^\\s*jsoup\\s*=\\s*\\{\\s*group\\s*=\\s*\"org\\.jsoup\"").containsMatchIn(catalog))
        val build = File("build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue("app/build.gradle.kts 必须依赖 libs.jsoup", build.contains("implementation(libs.jsoup)"))
        val hostSources =
            productionSources().filter { it.readText(Charsets.UTF_8).contains("org.jsoup") }
        assertTrue("jsoup 只允许出现在宿主文本工具里", hostSources.map { it.name } == listOf("HostTextTools.kt"))
        val text = File("src/main/java/com/dhhxfggg/pjm/domain/agent/host/HostTextTools.kt").readText(Charsets.UTF_8)
        assertTrue("必须用 Jsoup.parse 离线解析", text.contains("Jsoup.parse("))
    }
}
