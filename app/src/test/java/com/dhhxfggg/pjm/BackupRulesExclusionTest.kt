package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 云备份与换机直传规则守卫：files 域必须整体排除，不能只靠子目录黑名单。
 *
 * 背景：知识库原文、冷记忆、聊天附件/图片、解压暂存等明文文件都在 filesDir 根下的子路径，
 * 用 8 个子目录黑名单永远漏新目录；应用自有 .pjmbak 密码加密备份负责数据迁移。
 */
class BackupRulesExclusionTest {
    @Test
    fun legacyBackupRulesExcludeWholeFileDatabaseAndSharedPrefDomains() {
        val root = parse(File("src/main/res/xml/backup_rules.xml"))
        assertExcludesWholeDomain(root, "full-backup-content", "file")
        assertExcludesWholeDomain(root, "full-backup-content", "database")
        assertExcludesWholeDomain(root, "full-backup-content", "sharedpref")
    }

    @Test
    fun android12PlusCloudAndDeviceTransferExcludeWholeDomains() {
        val root = parse(File("src/main/res/xml/data_extraction_rules.xml"))
        for (section in listOf("cloud-backup", "device-transfer")) {
            for (domain in listOf("file", "database", "sharedpref", "root", "external")) {
                assertExcludesWholeDomain(root, section, domain)
            }
        }
    }

    private fun assertExcludesWholeDomain(
        root: Element,
        parentTag: String,
        domain: String,
    ) {
        val parent = if (root.tagName == parentTag) root else root.getElementsByTagName(parentTag).item(0) as Element
        val excludes = parent.getElementsByTagName("exclude")
        val matched =
            (0 until excludes.length).any { i ->
                val el = excludes.item(i) as Element
                el.getAttribute("domain") == domain && el.getAttribute("path") == "."
            }
        assertTrue("<$parentTag> 必须包含 <exclude domain=\"$domain\" path=\".\" />", matched)
    }

    private fun parse(file: File): Element {
        assertTrue("规则文件不存在：${file.absolutePath}", file.isFile)
        val dbf = DocumentBuilderFactory.newInstance()
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        return dbf.newDocumentBuilder().parse(file).documentElement
    }
}
