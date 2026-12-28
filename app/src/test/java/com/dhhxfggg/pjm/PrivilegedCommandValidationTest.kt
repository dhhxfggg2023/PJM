package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.shizuku.FileServerMain
import com.dhhxfggg.pjm.domain.shizuku.PrivilegedProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 特权文件队列命令行编码/解析校验与服务端拒绝行为（纯 JVM，计入 JaCoCo）。 */
class PrivilegedCommandValidationTest {
    private val token = "pjm_privileged_v1"

    @Test
    fun encodeRejectsPathSeparatorsAndNul() {
        val badPaths = listOf("/sdcard/a\tb", "/sdcard/a\nb", "/sdcard/a\rb", "/sdcard/a\u0000b")
        for (p in badPaths) {
            assertNull("含分隔符路径必须被 encode 拒绝: ${p.map { it.code }}", PrivilegedProtocol.encodeCommandLine(listOf("list", p)))
            assertNull(PrivilegedProtocol.encodeCommandLine(listOf("delete", p)))
            assertNull(PrivilegedProtocol.encodeCommandLine(listOf("copy", "/sdcard/ok", p)))
            assertNull(PrivilegedProtocol.encodeCommandLine(listOf("copy", p, "/sdcard/ok")))
            assertNull(PrivilegedProtocol.encodeCommandLine(listOf("walk", p, "8")))
        }
    }

    @Test
    fun encodeRejectsWrongArgCountsAndUnknownCommands() {
        assertNull(PrivilegedProtocol.encodeCommandLine(emptyList()))
        assertNull("copy 缺第 3 段必须拒绝", PrivilegedProtocol.encodeCommandLine(listOf("copy", "/sdcard/a")))
        assertNull(PrivilegedProtocol.encodeCommandLine(listOf("copy", "/sdcard/a", "")))
        assertNull("ping 多参必须拒绝", PrivilegedProtocol.encodeCommandLine(listOf("ping", "x")))
        assertNull("未知命令必须拒绝", PrivilegedProtocol.encodeCommandLine(listOf("chmod", "/sdcard/a")))
        assertNull(PrivilegedProtocol.encodeCommandLine(listOf("list", "/a", "extra")))
        assertNull(PrivilegedProtocol.encodeCommandLine(listOf("list", "")))
        assertNull(PrivilegedProtocol.encodeCommandLine(listOf("read")))
    }

    @Test
    fun decodeRejectsInvalidLinesFromServerPerspective() {
        assertNull("路径含 tab 被截成多段时必须拒绝而非截断", PrivilegedProtocol.decodeCommandLine("list\t/sdcard/a\tb"))
        assertNull(PrivilegedProtocol.decodeCommandLine("delete\t/sdcard/dir\tsub"))
        assertNull(PrivilegedProtocol.decodeCommandLine("copy\t/a"))
        assertNull(PrivilegedProtocol.decodeCommandLine("ping\textra"))
        assertNull(PrivilegedProtocol.decodeCommandLine("unknown\t/sdcard/a"))
        assertNull(PrivilegedProtocol.decodeCommandLine("list\t"))
        assertNull(PrivilegedProtocol.decodeCommandLine("walk\t/sdcard/a\t0"))
        assertNull(PrivilegedProtocol.decodeCommandLine("walk\t/sdcard/a\t-1"))
        assertNull(PrivilegedProtocol.decodeCommandLine("walk\t/sdcard/a\t65"))
        assertNull(PrivilegedProtocol.decodeCommandLine("walk\t/sdcard/a\tabc"))
        assertNull(PrivilegedProtocol.decodeCommandLine("walk\t/sdcard/a\t1.5"))
        assertNull(PrivilegedProtocol.decodeCommandLine("list\t/sdcard/a\u0000"))
        assertNull(PrivilegedProtocol.decodeCommandLine("list\t/sdcard/a\nb"))
        assertNull(PrivilegedProtocol.decodeCommandLine("list\t/sdcard/a\rb"))
    }

    @Test
    fun normalCommandsRoundTripThroughEncodeAndDecode() {
        val commands =
            listOf(
                listOf("ping"),
                listOf("list", "/storage/emulated/0/DCIM/My Pictures"),
                listOf("copy", "/storage/emulated/0/a b.mp4", "/storage/emulated/0/Android/data/com.dhhxfggg.pjm/files/c.mp4"),
                listOf("delete", "/storage/emulated/0/a/child"),
                listOf("exists", "/storage/emulated/0/a"),
                listOf("read", "/storage/emulated/0/a.txt"),
                listOf("walk", "/storage/emulated/0/Android/data"),
                listOf("walk", "/storage/emulated/0/Android/data", "1"),
                listOf("walk", "/storage/emulated/0/Android/data", "64"),
            )
        for (cmd in commands) {
            val encoded = PrivilegedProtocol.encodeCommandLine(cmd)
            assertNotNull("合法命令应能编码: $cmd", encoded)
            assertEquals("编码后必须能无损解码回参数列表: $cmd", cmd, PrivilegedProtocol.decodeCommandLine(encoded!!))
        }
    }

    @Test
    fun serverRejectsWrongLineCountWithErrorResponse() {
        withServerRequest("$token\nlist\t/sdcard\nextra\n") { resp ->
            assertEquals("ERR\tinvalid request\n", resp)
        }
        withServerRequest("$token\n") { resp ->
            assertEquals("服务端缺命令行也必须写回响应而不是让客户端超时", "ERR\tinvalid request\n", resp)
        }
    }

    @Test
    fun serverRejectsInvalidArgumentsAndKeepsValidPingAndAuth() {
        withServerRequest("$token\nping\textra\n") { resp ->
            assertEquals("ERR\tinvalid arguments\n", resp)
        }
        withServerRequest("$token\nwalk\t/storage/emulated/0\tabc\n") { resp ->
            assertEquals("ERR\tinvalid arguments\n", resp)
        }
        withServerRequest("wrong_token\nping\n") { resp ->
            assertEquals("ERR\tunauthorized\n", resp)
        }
        withServerRequest("$token\nping\n") { resp ->
            assertEquals("OK\tpong\n", resp)
        }
    }

    @Test
    fun serverSourceDoesNotLogTokenOrExceptionMessages() {
        val src = File("src/main/java/com/dhhxfggg/pjm/domain/shizuku/FileServerMain.kt").readText(Charsets.UTF_8)
        assertTrue("服务端日志不得打印首行 token", !src.contains("first=${'$'}"))
        assertTrue("服务端启动日志不得打印 ioDir 路径", !src.contains("ioDir=${'$'}ioDir"))
        assertTrue("服务端异常响应不得回传 e.message 泄露路径", !src.contains("\"ERR\t${'$'}{e.message}\""))
    }

    private fun withServerRequest(
        body: String,
        block: (String?) -> Unit,
    ) {
        val root = Files.createTempDirectory("pjm-server-req").toFile()
        try {
            val ioDir = File(root, "files/io").apply { mkdirs() }
            val seq = "test_${System.nanoTime()}"
            val reqFile = File(ioDir, "req_$seq.txt")
            reqFile.writeText(body, Charsets.UTF_8)
            val method =
                FileServerMain::class.java
                    .getDeclaredMethod("handleRequest", File::class.java, File::class.java)
                    .apply { isAccessible = true }
            method.invoke(FileServerMain, reqFile, ioDir)
            val respFile = File(ioDir, "resp_$seq.txt")
            block(if (respFile.exists()) respFile.readText(Charsets.UTF_8) else null)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun serverBridgeSourceLogsDoNotContainPathsOrThrowables() {
        val src = File("src/main/java/com/dhhxfggg/pjm/domain/shizuku/FileBridgeService.kt").readText(Charsets.UTF_8)
        for (leak in listOf("\$path", "\$srcPath", "\$destPath", "\$canonical", "\$allowedRoot", "\$srcCanonical")) {
            assertTrue("FileBridgeService 日志不得拼接路径变量 $leak", !src.contains(leak))
        }
        assertTrue("Log.e 不得把含路径异常 message 写进堆栈", !src.contains(", e)"))
    }
}
