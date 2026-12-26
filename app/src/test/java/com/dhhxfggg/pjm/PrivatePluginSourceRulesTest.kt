package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.plugin.PrivatePluginReleaseParser
import com.dhhxfggg.pjm.domain.plugin.PrivatePluginSourceRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.assertEquals as eq

/**
 * 私有插件源规则与 Release 解析的纯 JVM 回归。
 * 这些规则是安全边界：仓库名不能夹带路径/主机，资产名与下载 URL 必须受控。
 */
class PrivatePluginSourceRulesTest {
    @Test
    fun parseRepoAcceptsValidGitHubNamesAndTrimsSlash() {
        assertEquals("dhhxfggg2023" to "pjm-private-plugins", PrivatePluginSourceRules.parseRepo("  dhhxfggg2023/pjm-private-plugins/ "))
        assertEquals("a" to "b.c_d-e", PrivatePluginSourceRules.parseRepo("a/b.c_d-e"))
    }

    @Test
    fun parseRepoRejectsInjectionAndMissingSegments() {
        listOf(
            "api.github.com/repos/a/b",
            "owner/repo/extra",
            "owner",
            "-bad/repo",
            "owner/../etc",
            "owner/repo?x=1",
            "owner/repo#frag",
            "",
        ).forEach { assertNull(PrivatePluginSourceRules.parseRepo(it)) }
    }

    @Test
    fun apiBaseIsFixedHttpsGitHubHost() {
        assertEquals("https://api.github.com/repos/me/plugins", PrivatePluginSourceRules.apiBase("me", "plugins"))
    }

    @Test
    fun onlyPjmpluginAssetNamesAreAllowed() {
        assertTrue(PrivatePluginSourceRules.isAssetNameAllowed("minimax.pjmplugin"))
        assertFalse(PrivatePluginSourceRules.isAssetNameAllowed("a/b.pjmplugin"))
        assertFalse(PrivatePluginSourceRules.isAssetNameAllowed("a\\b.pjmplugin"))
        assertFalse(PrivatePluginSourceRules.isAssetNameAllowed("app-release.apk"))
        assertFalse(PrivatePluginSourceRules.isAssetNameAllowed("readme.md"))
    }

    @Test
    fun parseReleasesPicksOnlyHttpsPluginAssetsAndCapsCount() {
        val json =
            """
            [
              {"tag_name":"v1","published_at":"2026-12-26T10:00:00Z","assets":[
                {"id":1,"name":"app-release.apk","size":100,"browser_download_url":"https://example.com/a.apk"},
                {"id":2,"name":"mini.pjmplugin","size":2048,"browser_download_url":"https://example.com/mini.pjmplugin"},
                {"id":3,"name":"evil.pjmplugin","size":10,"browser_download_url":"http://127.0.0.1/evil.pjmplugin"}
              ]},
              {"tag_name":"v2","published_at":"2026-12-27T10:00:00Z","assets":[
                {"id":4,"name":"new.pjmplugin","size":4096,"browser_download_url":"https://example.com/new.pjmplugin"}
              ]}
            ]
            """.trimIndent()
        val assets = PrivatePluginReleaseParser.parseReleases("src1", json)
        eq(listOf("mini.pjmplugin", "new.pjmplugin"), assets.map { it.name })
        eq(2L, assets.first().assetId)
        eq(2048L, assets.first().size)
        eq("src1", assets.first().sourceId)
        eq(listOf("mini.pjmplugin"), PrivatePluginReleaseParser.parseReleases("src1", json, limit = 1).map { it.name })
    }

    @Test
    fun malformedJsonYieldsEmptyList() {
        assertTrue(PrivatePluginReleaseParser.parseReleases("src1", "not json").isEmpty())
        assertTrue(PrivatePluginReleaseParser.parseReleases("src1", "{}").isEmpty())
    }
}
