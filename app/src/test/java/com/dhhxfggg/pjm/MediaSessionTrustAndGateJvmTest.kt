package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.service.MediaSessionTrust
import com.dhhxfggg.pjm.domain.service.SongCountGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 纯 JVM 单测：覆盖媒体会话可信判定与播完去重门的全部边界分支（计入 JaCoCo）。 */
class MediaSessionTrustAndGateJvmTest {
    @Test
    fun trustedControllerRecognizesOwnPackageAndSystemTrustedOnly() {
        assertTrue(MediaSessionTrust.isTrustedController("com.dhhxfggg.pjm", systemTrusted = false, ownPackage = "com.dhhxfggg.pjm"))
        assertFalse(MediaSessionTrust.isTrustedController(null, systemTrusted = false, ownPackage = "com.dhhxfggg.pjm"))
        assertFalse(MediaSessionTrust.isTrustedController("  ", systemTrusted = false, ownPackage = "com.dhhxfggg.pjm"))
        assertFalse(MediaSessionTrust.isTrustedController("evil.app", systemTrusted = false, ownPackage = "com.dhhxfggg.pjm"))
        assertTrue(MediaSessionTrust.isTrustedController("evil.app", systemTrusted = true, ownPackage = "com.dhhxfggg.pjm"))
        assertTrue(MediaSessionTrust.isTrustedController("", systemTrusted = true, ownPackage = "com.dhhxfggg.pjm"))
    }

    @Test
    fun songCountGateDedupesSameTransitionWithinWindowAndResets() {
        val gate = SongCountGate(windowMs = 250L)
        assertTrue(gate.shouldCount(0, 1, 1000L))
        assertFalse(gate.shouldCount(0, 1, 1100L))
        assertTrue(gate.shouldCount(0, 1, 1300L))
        assertTrue(gate.shouldCount(1, 2, 1310L))
        gate.reset()
        assertTrue(gate.shouldCount(1, 2, 1315L))
    }
}
