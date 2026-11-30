package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.ShareUtils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批量分享超限保护的纯逻辑回归测试。
 *
 * 锁定的行为：只有超过安全上限（约 200 项，Binder 事务 1MB）才要求先打包；
 * 临界值本身不打包，避免无谓的容器生成。
 */
class ShareOverflowTest {
    private fun files(n: Int) = List(n) { File("/tmp/pjm-share/$it.jpg") }

    @Test
    fun doesNotPackAtOrBelowSafeLimit() {
        assertFalse(ShareUtils.shouldPackBeforeShare(files(0)))
        assertFalse(ShareUtils.shouldPackBeforeShare(files(1)))
        assertFalse(ShareUtils.shouldPackBeforeShare(files(200)))
    }

    @Test
    fun packsAboveSafeLimit() {
        assertTrue(ShareUtils.shouldPackBeforeShare(files(201)))
        assertTrue(ShareUtils.shouldPackBeforeShare(files(500)))
    }
}
