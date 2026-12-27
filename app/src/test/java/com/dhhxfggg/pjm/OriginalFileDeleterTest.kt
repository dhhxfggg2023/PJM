package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.OriginalFileDeleter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 入库后「删除源文件」的多通道回退契约。
 *
 * ### 为什么必须有这个测试
 * 真机反馈：开了「所有文件访问权限」（MANAGE_EXTERNAL_STORAGE）仍然提示
 * 「无法自动删除源文件，请手动删除」。
 * 原因是 Telegram 分享出来的是 androidx.core.content.FileProvider URI：
 * 1. query(_data) 只有 0 列或抛异常（logcat 里的 CursorWindow 报错），旧代码因此拿不到路径；
 * 2. 路径反查失败时 createDeleteRequest 返回 null，进入 performFinalDelete；
 * 3. performFinalDelete 从不先走 File(path).delete()、不走特权通道（Shizuku/内置 shell）、也不走 SAF 树，
 *    只调 contentResolver.delete(telegramUri)，全部被吞成「请手动删除」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OriginalFileDeleterTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun runDelete(
        uris: List<Uri>,
        resolvePath: (Uri) -> String? = { uri -> if (uri.scheme == "file") uri.path else null },
        hasAllFilesAccess: Boolean = true,
        isPrivilegedAvailable: () -> Boolean = { false },
        privilegedDelete: (String) -> Boolean = { false },
        safTreeDelete: (String) -> Boolean = { false },
        providerDelete: (Uri) -> Boolean = { false },
        isSafDocument: (Uri) -> Boolean = { false },
        safDocumentDelete: (Uri) -> Boolean = { false },
        existsAtPath: (String) -> Boolean = { File(it).exists() },
        uriStillExists: (Uri) -> Boolean = { false },
    ): OriginalFileDeleter.Result =
        kotlinx.coroutines.runBlocking {
            OriginalFileDeleter.deleteDirectly(
                context = context,
                uris = uris,
                resolvePath = resolvePath,
                hasAllFilesAccess = { hasAllFilesAccess },
                isPrivilegedAvailable = isPrivilegedAvailable,
                privilegedDelete = privilegedDelete,
                safTreeDelete = safTreeDelete,
                providerDelete = providerDelete,
                isSafDocument = isSafDocument,
                safDocumentDelete = safDocumentDelete,
                existsAtPath = existsAtPath,
                uriStillExists = uriStillExists,
            )
        }

    @Test
    fun fileUriIsDeletedByFileApiFirst() {
        val f = File.createTempFile("del_file_uri", ".txt", context.cacheDir).apply { writeText("abc") }
        var privilegedCalled = false
        val result =
            runDelete(
                uris = listOf(Uri.fromFile(f)),
                isPrivilegedAvailable = { true },
                privilegedDelete = {
                    privilegedCalled = true
                    true
                },
            )
        assertTrue(result.allDeleted)
        assertFalse("File API 已删成功时无需再调特权通道", privilegedCalled)
        assertFalse(f.exists())
    }

    @Test
    fun telegramStyleUriWithResolvedPathUsesFileApiWhenAllFilesAccessGranted() {
        val dir = File(context.cacheDir, "fake_tg_${System.nanoTime()}").apply { mkdirs() }
        val real = File(dir, "sample.7z").apply { writeText("dummy") }
        val providerUri = Uri.parse("content://org.telegram.messenger.web.provider/external_files/Android/data/org.telegram.messenger.web/files/Telegram/Telegram%20Files/sample.7z")

        val result =
            runDelete(
                uris = listOf(providerUri),
                resolvePath = { real.absolutePath },
                hasAllFilesAccess = true,
                providerDelete = { false },
            )
        assertTrue("拿到真实路径后应能用 File API 删除", result.allDeleted)
        assertFalse(real.exists())
    }

    @Test
    fun androidDataPathFallsBackToPrivilegedChannelWhenFileApiCannotDelete() {
        val targetPath = "/storage/emulated/0/Android/data/org.telegram.messenger.web/files/Telegram/Telegram Files/a.7z"
        val providerUri = Uri.parse("content://org.telegram.messenger.web.provider/doc/123")
        var exists = true
        val privilegedPaths = mutableListOf<String>()

        val result =
            runDelete(
                uris = listOf(providerUri),
                resolvePath = { targetPath },
                isPrivilegedAvailable = { true },
                privilegedDelete = { path ->
                    privilegedPaths.add(path)
                    exists = false
                    true
                },
                existsAtPath = { exists },
            )
        assertTrue("Android/data 目录应通过特权通道删除", result.allDeleted)
        assertEquals(listOf(targetPath), privilegedPaths)
        assertFalse(exists)
    }

    @Test
    fun androidDataPathFallsBackToAuthorizedSafTreeWhenPrivilegedUnavailable() {
        val targetPath = "/storage/emulated/0/Android/data/org.telegram.messenger.web/files/Telegram/Telegram Files/b.7z"
        val providerUri = Uri.parse("content://org.telegram.messenger.web.provider/doc/456")
        var exists = true
        val safPaths = mutableListOf<String>()

        val result =
            runDelete(
                uris = listOf(providerUri),
                resolvePath = { targetPath },
                isPrivilegedAvailable = { false },
                safTreeDelete = { path ->
                    safPaths.add(path)
                    exists = false
                    true
                },
                existsAtPath = { exists },
            )
        assertTrue("有 SAF 存储根/目录授权时应能通过 SAF 树删除 Android/data 文件", result.allDeleted)
        assertEquals(listOf(targetPath), safPaths)
    }

    @Test
    fun neverReportsDeletedWhenUnderlyingFileStillExists() {
        val providerUri = Uri.parse("content://some.provider/item/1")
        // 所有底层通道都「假装成功」（返回 true），但回查发现文件仍在！
        val result =
            runDelete(
                uris = listOf(providerUri),
                resolvePath = { "/storage/emulated/0/Download/fake.7z" },
                providerDelete = { true },
                existsAtPath = { true },
                uriStillExists = { true },
            )
        assertTrue("底层假成功不能算删掉，文件仍存在时必须留给用户", result.remaining.isNotEmpty())
        assertEquals(listOf(providerUri), result.remaining)
    }

    @Test
    fun partialFailureOnlyKeepsUndeletedUrisInRemaining() {
        val okFile = File(context.cacheDir, "ok_${System.nanoTime()}.txt").apply { writeText("ok") }
        val failUri = Uri.parse("content://other.provider/item/2")
        val result =
            runDelete(
                uris = listOf(Uri.fromFile(okFile), failUri),
                providerDelete = { false },
                uriStillExists = { uri -> uri == failUri },
            )
        assertEquals(listOf(failUri), result.remaining)
        assertFalse(okFile.exists())
    }

    @Test
    fun treeDocumentIdMappingBuildsCorrectExternalStorageProviderChildUri() {
        // primary:Android/data/org.telegram.../a.7z → com.android.externalstorage.documents 的 document uri
        val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3A")
        val child = OriginalFileDeleter.buildDocumentUriForPath(tree, "/storage/emulated/0/Android/data/pkg/files/a.7z")
        assertEquals("content://com.android.externalstorage.documents/tree/primary%3A/document/primary%3AAndroid%2Fdata%2Fpkg%2Ffiles%2Fa.7z", child?.toString())
    }

    @Test
    fun nonCoveredTreeDoesNotProduceDocumentUri() {
        val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3APictures")
        val child = OriginalFileDeleter.buildDocumentUriForPath(tree, "/storage/emulated/0/Download/a.7z")
        assertEquals(null, child)
    }

    @Test
    fun pathFromFileDescriptorReadsProcSelfFdSymlinkAndRejectsNonStorageTargets() {
        val uri = Uri.parse("content://org.telegram.messenger.web.provider/doc/1")
        var linkPathSeen: String? = null
        val resolved =
            OriginalFileDeleter.pathFromFileDescriptor(
                context = context,
                uri = uri,
                readLink = { fdPath ->
                    linkPathSeen = fdPath
                    "/storage/emulated/0/Android/data/org.telegram.messenger.web/files/Telegram/Telegram Files/x.7z"
                },
                openFd = {
                    android.os.ParcelFileDescriptor.open(
                        File(context.cacheDir, "dummy_fd_${System.nanoTime()}").apply { writeText("x") },
                        android.os.ParcelFileDescriptor.MODE_READ_ONLY,
                    )
                },
            )
        assertEquals("/storage/emulated/0/Android/data/org.telegram.messenger.web/files/Telegram/Telegram Files/x.7z", resolved)
        assertTrue(linkPathSeen!!.startsWith("/proc/self/fd/"))

        // 管道/匿名内存 fd 指向 pipe:[123] 或 /memfd:...，绝不能当成文件路径去删
        val pipeLink =
            OriginalFileDeleter.pathFromFileDescriptor(
                context = context,
                uri = uri,
                readLink = { "pipe:[12345]" },
                openFd = {
                    android.os.ParcelFileDescriptor.open(
                        File(context.cacheDir, "dummy_fd2_${System.nanoTime()}").apply { writeText("x") },
                        android.os.ParcelFileDescriptor.MODE_READ_ONLY,
                    )
                },
            )
        assertEquals(null, pipeLink)
    }

    @Test
    fun resolveRealPathReadsPrimaryDocumentIdWithoutCrashingOnZeroColumnCursor() {
        val docUri =
            android.provider.DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Android/data/org.telegram.messenger.web/files/Telegram/Telegram Files/a.7z",
            )
        // ExternalStorageProvider documentId 形如 primary:Android/...；未注册的 provider 上 query 抛异常也应安全回退
        val resolved = OriginalFileDeleter.resolveRealPath(context, docUri)
        assertEquals("/storage/emulated/0/Android/data/org.telegram.messenger.web/files/Telegram/Telegram Files/a.7z", resolved)
    }

    @Test
    fun resolveRealPathConvertsSlashPrefixedDocumentIdToo() {
        // 有的厂商 documentId 冒号后带 /（如 primary:/Download/a.7z），统一规整
        val uri = android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:/Download/b.7z")
        assertEquals("/storage/emulated/0/Download/b.7z", OriginalFileDeleter.resolveRealPath(context, uri))
    }
}
