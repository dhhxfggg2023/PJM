package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.navigation.SizeFilterRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `SizeFilterRoute` 的负数哨兵行为（#257）。
 *
 * 138 号指出：旧实现只把「等于 Long.MAX_VALUE」当作「无上限」，
 * 而这条约定只写在注释里 —— 任何传 -1L 之类哨兵值的调用方都会拼出 `sizeMax=-1`，
 * 并被解析成真实上限，筛选结果恒为空。
 *
 * 现在**所有**负值与 Long.MAX_VALUE 都按「无上限」处理。
 */
class F8SizeFilterRouteSentinelTest {
    @Test
    fun negativeUpperBoundIsTreatedAsUnbounded() {
        val route = SizeFilterRoute.build("images", 1_000L, -1L)
        assertEquals("负数上界必须被当成「无上限」而省略", "file_viewer/images?sizeMin=1000", route)
        assertNull("省略后不该解析出 sizeMax", SizeFilterRoute.parseSizeMax(route))
    }

    @Test
    fun anyNegativeUpperBoundIsUnbounded() {
        listOf(-1L, -2L, Long.MIN_VALUE, -1_000_000L).forEach { sentinel ->
            val route = SizeFilterRoute.build("videos", 0L, sentinel)
            assertNull("哨兵 " + sentinel + " 必须被当成「无上限」", SizeFilterRoute.parseSizeMax(route))
        }
    }

    @Test
    fun maxValueUpperBoundIsStillUnbounded() {
        val route = SizeFilterRoute.build("audios", 0L, Long.MAX_VALUE)
        assertNull("Long.MAX_VALUE 仍表示「无上限」", SizeFilterRoute.parseSizeMax(route))
        assertEquals(0L, SizeFilterRoute.parseSizeMin(route))
    }

    @Test
    fun negativeUpperBoundKeepsSizeMin() {
        val route = SizeFilterRoute.build("others", 42L, -1L)
        assertEquals("下界必须保留", 42L, SizeFilterRoute.parseSizeMin(route))
    }

    @Test
    fun negativeParsedSizeValueIsNormalizedToNull() {
        // 解析侧同样要按「负数非法」处理：路由里出现 sizeMax=-5 时不能当成真实上限
        assertNull(SizeFilterRoute.parseSizeValue("-5"))
        assertNull(SizeFilterRoute.parseSizeValue("-1"))
        assertNull(SizeFilterRoute.parseSizeValue(""))
        assertNull(SizeFilterRoute.parseSizeValue("   "))
        assertNull(SizeFilterRoute.parseSizeValue(null))
        assertNull(SizeFilterRoute.parseSizeValue("abc"))
    }

    @Test
    fun positiveParsedSizeValueIsKept() {
        assertEquals(0L, SizeFilterRoute.parseSizeValue("0"))
        assertEquals(99L, SizeFilterRoute.parseSizeValue("99"))
        assertEquals(99L, SizeFilterRoute.parseSizeValue("  99  "))
    }
}
