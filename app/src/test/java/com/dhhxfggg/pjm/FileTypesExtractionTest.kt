package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.FileTypes
import com.dhhxfggg.pjm.domain.util.FileUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** S28：文件类型集合抽取到 FileTypes，FileUtils 仅保留兼容委托，避免两份事实来源。 */
class FileTypesExtractionTest {
    @Test
    fun fileTypesAreSingleSourceOfTruth() {
        val source = File("src/main/java/com/dhhxfggg/pjm/domain/util/FileTypes.kt").readText(Charsets.UTF_8)
        val delegate = File("src/main/java/com/dhhxfggg/pjm/domain/util/FileUtils.kt").readText(Charsets.UTF_8)
        assertTrue("FileTypes 必须持有扩展名集合", source.contains("object FileTypes") && source.contains("val IMAGE_EXT"))
        assertTrue("FileUtils 只保留委托，不得再定义集合", delegate.contains("FileTypes.IMAGE_EXT") && !delegate.contains("\"jfif\""))
        assertEquals(FileTypes.IMAGE_EXT, FileUtils.IMAGE_EXT)
        assertEquals(FileTypes.VIDEO_EXT, FileUtils.VIDEO_EXT)
        assertEquals(FileTypes.AUDIO_EXT, FileUtils.AUDIO_EXT)
        assertEquals(FileTypes.TEXT_EXT, FileUtils.TEXT_EXT)
        assertTrue(FileTypes.IMAGE_EXT.contains("png"))
    }
}
