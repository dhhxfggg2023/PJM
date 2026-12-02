package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.zip.UnsupportedZipFeatureException
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 加密压缩包必须走「请求密码」路径的回归测试。
 *
 * 根因：commons-compress 1.27 的 ZipFile 打开加密条目时抛的是
 * UnsupportedZipFeatureException(Feature.ENCRYPTION)，消息为
 * "Unsupported feature ENCRYPTION used in entry ..."，既不是 PasswordRequiredException，
 * 也不含 password/decrypt。旧版 isPasswordError 三个判据全部落空，异常被归类成 FAILED，
 * 于是加密包被当作普通文件入库（进 others），用户永远看不到密码输入框。
 */
class EncryptedArchiveTest {
    @Test
    fun encryptionFeatureIsRecognizedAsPasswordRequired() {
        val ex =
            UnsupportedZipFeatureException(
                UnsupportedZipFeatureException.Feature.ENCRYPTION,
                ZipArchiveEntry("secret.txt"),
            )
        assertTrue(
            "ENCRYPTION 特性异常必须识别为需要密码，否则加密 ZIP 会按普通文件入库",
            SevenZipUtils.isPasswordError(ex),
        )
    }

    @Test
    fun otherUnsupportedFeatureIsNotTreatedAsPasswordRequired() {
        val ex =
            UnsupportedZipFeatureException(
                UnsupportedZipFeatureException.Feature.METHOD,
                ZipArchiveEntry("data.txt"),
            )
        assertFalse(
            "非加密特性不能误判为需要密码",
            SevenZipUtils.isPasswordError(ex),
        )
    }

    @Test
    fun legacyPasswordSignalsStillRecognized() {
        assertTrue(
            "PasswordRequiredException 仍须识别",
            SevenZipUtils.isPasswordError(PasswordRequiredException("zip")),
        )
        assertTrue(
            "含 password 措辞的异常仍须识别",
            SevenZipUtils.isPasswordError(Exception("Cannot open encrypted without password")),
        )
        assertTrue(
            "含 decrypt 措辞的异常仍须识别",
            SevenZipUtils.isPasswordError(Exception("cannot decrypt entry")),
        )
    }
}
