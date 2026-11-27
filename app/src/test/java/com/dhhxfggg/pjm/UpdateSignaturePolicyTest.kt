package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.UpdateSignaturePolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 应用内更新包的信任判定。
 *
 * 原实现只比对「下载包的签名 == 已安装包的签名」。这条规则的前提是「已安装包可信」，
 * 而设备上如果被换成了同包名的伪造版（克隆/root 环境替换），信任根就一起被替换了 ——
 * 于是任何用同一张伪造证书签的包都能装进来。加一层内置指纹白名单可以切断这条链。
 */
class UpdateSignaturePolicyTest {
    private val pinned = setOf("aaaa", "bbbb")

    @Test
    fun matchingPinnedAndInstalled_isTrusted() {
        assertTrue(UpdateSignaturePolicy.isTrusted(setOf("aaaa"), setOf("aaaa", "cccc"), pinned))
    }

    @Test
    fun installedMatchesButNotPinned_isRejected() {
        // 关键用例：设备上装的是伪造版，用同一张伪造证书签的新包 —— 旧实现会放行
        assertFalse(UpdateSignaturePolicy.isTrusted(setOf("ffff"), setOf("ffff"), pinned))
    }

    @Test
    fun pinnedButDiffersFromInstalled_isRejected() {
        // 反过来也要挡：白名单里有，但和已安装包不一致 → 系统安装器本来也会拒，提前挡掉更清晰
        assertFalse(UpdateSignaturePolicy.isTrusted(setOf("aaaa"), setOf("bbbb"), pinned))
    }

    @Test
    fun emptySets_areRejected() {
        // 读不到签名时不能默认信任（getPackageArchiveInfo 失败会返回空集）
        assertFalse(UpdateSignaturePolicy.isTrusted(emptySet(), setOf("aaaa"), pinned))
        assertFalse(UpdateSignaturePolicy.isTrusted(setOf("aaaa"), emptySet(), pinned))
    }

    @Test
    fun multiSigner_allMustBePinned() {
        // 多签名包只要有一张不在白名单里就拒绝：混合签名是绕过单证书校验的常见手法
        assertFalse(UpdateSignaturePolicy.isTrusted(setOf("aaaa", "ffff"), setOf("aaaa", "ffff"), pinned))
    }

    @Test
    fun realPinnedSetIsNotEmpty() {
        // 防止有人把白名单清空（那会让所有更新都被拒），也防止拼写错误变成空集合
        assertTrue("内置指纹白名单不能为空", UpdateSignaturePolicy.PINNED_SHA256.isNotEmpty())
    }
}
