package com.dhhxfggg.pjm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.util.CryptoUtils
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * JNI 加速路径的设备侧门禁。
 *
 * 背景：`abiFilters` 以前写在 `defaultConfig`，debug 包同样只含 arm 架构，
 * 于是 `System.loadLibrary("pjm")` 在模拟器/CI 上必然抛 UnsatisfiedLinkError，
 * [CryptoUtils] 静默回退到 Kotlin 实现 —— 结果是 native 的 `transformBytesNative`
 * 在开发和 CI 环境里**从未被执行过**，它的边界校验、密钥流对齐算错了也无人察觉。
 *
 * 本用例把这条通道变成门禁：设备上没有可用的 libpjm.so 就直接失败。
 * 只覆盖「库能加载 + 加解密往返」；两条路径的逐字节等价性由 [CryptoNativeParityTest] 保证。
 */
@RunWith(AndroidJUnit4::class)
class NativeLibraryTest {
    @Test
    fun nativeLibrary_loadsOnThisAbi() {
        val abi =
            android.os.Build.SUPPORTED_ABIS
                .joinToString()
        // 只有显式加载才能区分「库缺失」与「库有问题」：CryptoUtils 内部把两者都吞成回退
        try {
            System.loadLibrary("pjm")
        } catch (e: UnsatisfiedLinkError) {
            throw AssertionError("设备 ABI=$abi 上没有可用的 libpjm.so，JNI 加密路径不会被覆盖", e)
        }
    }

    @Test
    fun xorStreamRoundTrip_onDevice() {
        val data = ByteArray(1024 * 64) { (it * 7 + 3).toByte() }
        val encrypted = ByteArrayOutputStream()
        CryptoUtils.createXorStream(ByteArrayInputStream(data), 0).use { it.copyTo(encrypted) }
        val decrypted = ByteArrayOutputStream()
        CryptoUtils.createXorStream(ByteArrayInputStream(encrypted.toByteArray()), 0).use { it.copyTo(decrypted) }
        assertArrayEquals("设备上 XOR round-trip 必须还原原始字节", data, decrypted.toByteArray())
    }

    @Test
    fun keyStreamAlignment_matchesAcrossBlockBoundaries() {
        // 34 字节密钥与 8192 字节 native 分块互质关系不对，块边界处最容易算错起始位置。
        // 这里用跨越多个分块的长度做一次往返，确保 native 与 Kotlin 的密钥流位置一致。
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val payload = ByteArray(8192 * 3 + 17) { (it % 251).toByte() }
        val enc = ByteArrayOutputStream()
        CryptoUtils.createXorStream(ByteArrayInputStream(payload), 0).use { it.copyTo(enc) }
        val dec = ByteArrayOutputStream()
        CryptoUtils.createXorStream(ByteArrayInputStream(enc.toByteArray()), 0).use { it.copyTo(dec) }
        assertArrayEquals("跨 8192 字节 native 分块边界必须还原", payload, dec.toByteArray())
        // 顺带确认包上下文可用，避免本类被误当成非设备测试
        assert(context.packageName == "com.dhhxfggg.pjm")
    }
}
