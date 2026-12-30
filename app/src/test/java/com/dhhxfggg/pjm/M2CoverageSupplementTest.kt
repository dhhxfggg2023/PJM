package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.NO_ANSWER_PLACEHOLDER
import com.dhhxfggg.pjm.domain.ai.RepeatStreak
import com.dhhxfggg.pjm.domain.ai.SessionGrants
import com.dhhxfggg.pjm.domain.ai.SessionOutboundGuard
import com.dhhxfggg.pjm.domain.ai.StoredAnswerText
import com.dhhxfggg.pjm.domain.ai.TRUNCATED_STREAM_MARK
import com.dhhxfggg.pjm.domain.ai.guessImageMime
import com.dhhxfggg.pjm.domain.ai.withTruncationMark
import com.dhhxfggg.pjm.domain.util.DurableFiles
import com.dhhxfggg.pjm.domain.util.TakeoverIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** M2 纯 JVM 覆盖率补测：AI 授权/泄露保护/回答标记与原子文件替换。 */
class M2CoverageSupplementTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun grantsAreScopedAndRevokedByToolPrefix() {
        val grants = SessionGrants()
        grants.grant("s1", "read_file|images/a.jpg")
        assertTrue(grants.isGranted("s1", "read_file|images/a.jpg"))
        assertFalse(grants.isGranted("s2", "read_file|images/a.jpg"))
        grants.revokeTool("read_file")
        assertFalse(grants.isGranted("s1", "read_file|images/a.jpg"))
        grants.revokeTool(" ")
        grants.grant("s1", "x")
        grants.forget("s1")
        assertFalse(grants.isGranted("s1", "x"))
        grants.grant("s2", "y")
        grants.clear()
        assertFalse(grants.isGranted("s2", "y"))
        grants.syncPolicyEpoch(1L)
        grants.grant("s2", "z")
        grants.syncPolicyEpoch(2L)
        assertFalse(grants.isGranted("s2", "z"))
    }

    @Test
    fun outboundGuardRemembersDeduplicatesAndForgets() {
        val guard = SessionOutboundGuard()
        assertTrue(guard.fragments("s1").isEmpty())
        guard.remember("s1", "  ")
        assertTrue(guard.fragments("s1").isEmpty())
        guard.remember("s1", "合同正文")
        guard.remember("s1", "合同正文")
        assertEquals(listOf("合同正文"), guard.fragments("s1"))
        guard.forget("s1")
        assertTrue(guard.fragments("s1").isEmpty())
        guard.remember("s2", "段落")
        guard.clear()
        assertTrue(guard.fragments("s2").isEmpty())
    }

    @Test
    fun truncationMarkAndLocalizationAreExact() {
        assertEquals("ok", withTruncationMark("ok", com.dhhxfggg.pjm.domain.ai.AiEndReason.COMPLETED))
        assertEquals("ok" + TRUNCATED_STREAM_MARK, withTruncationMark("ok", com.dhhxfggg.pjm.domain.ai.AiEndReason.TRUNCATED))
        assertEquals("[placeholder]", StoredAnswerText.localized(NO_ANSWER_PLACEHOLDER, "[placeholder]", "[truncated]"))
        assertEquals("ok[truncated]", StoredAnswerText.localized("ok" + TRUNCATED_STREAM_MARK, "[placeholder]", "[truncated]"))
        assertEquals("ok", StoredAnswerText.localized("ok", "[placeholder]", "[truncated]"))
    }

    @Test
    fun repeatStreakWarnsAfterThreshold() {
        val streak = RepeatStreak()
        val call = AiToolCall(name = "read_cabinet_file", arguments = "{}")
        assertEquals(1, streak.observe(call))
        assertFalse(streak.shouldWarn())
        assertEquals(2, streak.observe(call))
        assertEquals(3, streak.observe(call))
        assertTrue(streak.shouldWarn())
        assertTrue(streak.warningText().contains("3"))
    }

    @Test
    fun imageMimeDetectionByMagicBytes() {
        assertEquals("image/jpeg", guessImageMime(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())))
        assertEquals("image/png", guessImageMime(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)))
        assertEquals("image/webp", guessImageMime("RIFFxxxxWEBP".toByteArray()))
        assertEquals("image/gif", guessImageMime("GIF89a".toByteArray()))
        assertEquals("image/heic", guessImageMime(byteArrayOf(0, 0, 0, 0x18, 0x66, 0x74, 0x79, 0x70, 0x68, 0x65, 0x69, 0x63)))
        assertEquals("image/jpeg", guessImageMime(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun takeoverIdentityIsStable() {
        val a = TakeoverIdentity.of(1234L, 1_700_000_000_000L)
        val b = TakeoverIdentity.of(1234L, 1_700_000_000_500L)
        assertEquals(a, b)
        assertTrue(TakeoverIdentity.isKnown(1234L, 1_700_000_000L))
        assertFalse(TakeoverIdentity.isKnown(0L, 1_700_000_000L))
    }

    @Test
    fun durableFilesReplaceFileAndCreateParent() {
        val dir = File(tempDir.root, "sub").apply { mkdirs() }
        val target = File(dir, "result.txt")
        val temp = File(dir, "staged.txt")
        temp.writeText("new")
        DurableFiles.replaceFile(temp, target)
        assertEquals("new", target.readText())
        assertFalse(temp.exists())
        DurableFiles.writeAtomically(File(dir, "second.txt"), "second")
        assertEquals("second", File(dir, "second.txt").readText())
    }
}
