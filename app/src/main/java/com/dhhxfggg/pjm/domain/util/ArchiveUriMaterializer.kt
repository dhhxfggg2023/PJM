package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/**
 * 第三方 content URI 的压缩包：先物化到私有文件再解压，全程不碰 provider 的 fd。
 * provider 死亡会连带杀 PJM；openFileDescriptor("r") 可能是不可 seek 的 pipe；
 * 权限随来源 Activity 结束失效。物化到 filesDir（与解压产物同卷）后 finally 删除。
 */
internal object ArchiveUriMaterializer {
    suspend fun materializeAndExtract(
        context: Context,
        uri: Uri,
        fileName: String,
        password: CharArray?,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ): SevenZipUtils.ExtractOutcome {
        val appContext = context.applicationContext
        return try {
            var result: SevenZipUtils.ExtractOutcome? = null
            SevenZipUtils.materializeToTempFile(appContext, uri, fileName) { temp ->
                // file:// 再进 extractArchive 时会被 scheme 守卫跳过物化，不会递归。
                result = SevenZipUtils.extractArchive(appContext, Uri.fromFile(temp), password, onStatus, onProgress, onEntry)
            }
            result ?: SevenZipUtils.ExtractOutcome.NOT_AN_ARCHIVE
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            SevenZipUtils.ExtractOutcome.NOT_AN_ARCHIVE
        }
    }
}
