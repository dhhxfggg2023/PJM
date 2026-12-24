package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.RefreshThrottle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 批量导入时服务端索引刷新的最小间隔节流。 */
class RefreshThrottleTest {
    @Test
    fun throttlesBurstAndAllowsTrailingRefresh() {
        val throttle = RefreshThrottle(minIntervalMs = 2000L)
        assertTrue(throttle.tryAcquire(1000L))
        assertEquals(2000L, throttle.delayBeforeNext(1000L))
        assertFalse(throttle.tryAcquire(1500L))
        assertEquals(1500L, throttle.delayBeforeNext(1500L))
        throttle.release()
        assertFalse(throttle.tryAcquire(2500L))
        assertEquals(500L, throttle.delayBeforeNext(2500L))
        assertTrue(throttle.tryAcquire(3000L))
        throttle.release()
    }
}
