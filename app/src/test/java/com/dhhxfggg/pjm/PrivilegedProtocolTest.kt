package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.shizuku.PrivilegedProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-5：特权通道线路格式的唯一契约，服务端与客户端共用同一套编解码。 */
class PrivilegedProtocolTest {
    @Test
    fun listEntry_roundTrip_directoryAndFile() {
        val dir = PrivilegedProtocol.encodeListEntry(true, "a|b", 0L)
        val file = PrivilegedProtocol.encodeListEntry(false, "x|y.mp4", 123L)
        val parsedDir = PrivilegedProtocol.parseListEntry(dir)!!
        val parsedFile = PrivilegedProtocol.parseListEntry(file)!!
        assertTrue(parsedDir.isDirectory)
        assertFalse(parsedFile.isDirectory)
        assertEquals("a|b", parsedDir.name)
        assertEquals("x|y.mp4", parsedFile.name)
        assertEquals(123L, parsedFile.size)
    }

    @Test
    fun listEntry_missingSize_defaultsToZero() {
        val parsed = PrivilegedProtocol.parseListEntry("F\u0000only-name")!!
        assertEquals("only-name", parsed.name)
        assertEquals(0L, parsed.size)
    }

    @Test
    fun listEntry_malformed_isSkipped() {
        assertNull(PrivilegedProtocol.parseListEntry(""))
        assertNull(PrivilegedProtocol.parseListEntry("noseparator"))
    }

    @Test
    fun walkEntry_roundTrip_andIgnoresDirectories() {
        val entry = PrivilegedProtocol.encodeWalkEntry("/storage/emulated/0/a|b.mp4", 42L)
        val parsed = PrivilegedProtocol.parseWalkEntry(entry)!!
        assertEquals("/storage/emulated/0/a|b.mp4", parsed.first)
        assertEquals(42L, parsed.second)
        assertNull(PrivilegedProtocol.parseWalkEntry("D\u0000dir\u000099"))
        assertNull(PrivilegedProtocol.parseWalkEntry("F\u0000path"))
    }

    @Test
    fun caps_matchBothChannels() {
        assertEquals(4000, PrivilegedProtocol.LIST_MAX_ENTRIES)
        assertEquals(20000, PrivilegedProtocol.WALK_MAX_ENTRIES)
    }
}
