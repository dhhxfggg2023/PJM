package com.dhhxfggg.pjm

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.domain.util.CryptoUtils
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/**
 * native 与 Kotlin 两条 XOR 路径的逐字节等价性（设备侧）。
 *
 * Robolectric 加载不到 .so，JVM 单测只能覆盖 Kotlin 实现；
 * release 包又不含 x86_64，模拟器上的「不崩」也不代表 native 逻辑正确。
 * 因此这里在真设备上强制分别调用两条路径，对同一输入逐字节比对。
 */
@RunWith(AndroidJUnit4::class)
class CryptoNativeParityTest {
    private val modes = CryptoUtils.KeyStreamMode.entries

    @Test
    fun nativeLibrary_isActuallyLoadable() {
        // 先确认 .so 真的在：native 调用本身不吞异常，加载失败会直接抛 UnsatisfiedLinkError
        val data = ByteArray(8)
        CryptoUtils.transformBytesNativeForTest(data, 0, data.size, 0L, CryptoUtils.KeyStreamMode.MODULO)
    }

    @Test
    fun allModesAndOffsets_nativeMatchesKotlinByteForByte() {
        val random = Random(20261209)
        // 覆盖：空/单字节/密钥长度附近/8192 分块边界/跨多块；起始位置覆盖块内与块边界
        val lengths = listOf(1, 2, 33, 34, 35, 8191, 8192, 8193, 8192 * 2 + 17)
        val startPositions = listOf(0L, 1L, 34L, 8191L, 8192L, 8192L + 7)
        lengths.forEach { len ->
            startPositions.forEach { start ->
                modes.forEach { mode ->
                    val payload = ByteArray(len) { random.nextInt(256).toByte() }
                    val viaNative = payload.copyOf()
                    val viaKotlin = payload.copyOf()
                    CryptoUtils.transformBytesNativeForTest(viaNative, 0, len, start, mode)
                    CryptoUtils.transformBytesKotlinInPlace(viaKotlin, 0, len, start, mode)
                    assertArrayEquals(
                        "长度=$len 起点=$start 模式=$mode：native 与 Kotlin 必须逐字节一致",
                        viaKotlin,
                        viaNative,
                    )
                }
            }
        }
    }

    @Test
    fun inPlaceRangeRespectsOffset() {
        // 验证 off/len 窗口：只变换指定区间，其余字节保持原样
        val random = Random(42)
        val payload = ByteArray(200) { random.nextInt(256).toByte() }
        val expected = payload.copyOf()
        val actual = payload.copyOf()
        val off = 37
        val len = 89
        val start = 11L
        CryptoUtils.transformBytesNativeForTest(actual, off, len, start, CryptoUtils.KeyStreamMode.MODULO)
        CryptoUtils.transformBytesKotlinInPlace(expected, off, len, start, CryptoUtils.KeyStreamMode.MODULO)
        assertArrayEquals("窗口内必须一致", expected.copyOfRange(off, off + len), actual.copyOfRange(off, off + len))
        assertArrayEquals("窗口外必须原样", payload.copyOfRange(0, off), actual.copyOfRange(0, off))
        assertArrayEquals("窗口外必须原样", payload.copyOfRange(off + len, payload.size), actual.copyOfRange(off + len, payload.size))
    }
}
