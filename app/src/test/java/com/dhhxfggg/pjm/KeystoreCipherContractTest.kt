package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 密钥库别名与存储格式是**跨版本兼容契约**：改了别名，用户已保存的
 * API Key / 解压密码 / 搜索 Key 会全部解不开。用源码级守卫钉住，
 * 避免合并加密原语或重构时无意改动。
 */
class KeystoreCipherContractTest {
    @Test
    fun aliasesAndFormatStayStable() {
        val root = File("src/main/java/com/dhhxfggg/pjm")
        val ai = File(root, "domain/ai/AiCredentialStore.kt").readText()
        val archive = File(root, "domain/util/ArchivePasswordStore.kt").readText()
        val search = File(root, "domain/ai/search/SearchCredentialCipher.kt").readText()
        val cipher = File(root, "domain/util/KeystoreCipher.kt").readText()

        assertTrue(ai.contains("pjm_ai_api_key"))
        assertTrue(archive.contains("pjm_archive_password_key"))
        assertTrue(search.contains("pjm_search_api_key"))
        assertTrue(search.contains("v1:"))
        assertTrue(cipher.contains("AES/GCM/NoPadding"))
        assertTrue(cipher.contains("GCM_TAG_BITS = 128"))
        // 所有凭据存储都委托到唯一原语，不再各自复制 KeyGenParameterSpec
        assertTrue(ai.contains("KeystoreCipher.seal") && ai.contains("KeystoreCipher.open"))
        assertTrue(archive.contains("KeystoreCipher.seal") && archive.contains("KeystoreCipher.open"))
        assertTrue(search.contains("KeystoreCipher.seal") && search.contains("KeystoreCipher.open"))
    }
}
