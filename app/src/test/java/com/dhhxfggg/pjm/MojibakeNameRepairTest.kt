package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.MojibakeNameRepair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MojibakeNameRepairTest {
    @Test
    fun repairsUtf8DecodedAsLatin1ChineseNames() {
        val garbled = String("晴天".toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        assertEquals("晴天.mp3", MojibakeNameRepair.repair("$garbled.mp3"))
        assertTrue(MojibakeNameRepair.looksMojibake("$garbled.mp3"))
    }

    @Test
    fun leavesReadableNamesUntouched() {
        assertEquals("晴天.mp3", MojibakeNameRepair.repair("晴天.mp3"))
        assertEquals("My Song (2026).flac", MojibakeNameRepair.repair("My Song (2026).flac"))
        assertEquals("-6154391877373861498_121.jpg", MojibakeNameRepair.repair("-6154391877373861498_121.jpg"))
        assertFalse(MojibakeNameRepair.looksMojibake("晴天.mp3"))
        assertFalse(MojibakeNameRepair.looksMojibake("My Song.mp3"))
    }
}
