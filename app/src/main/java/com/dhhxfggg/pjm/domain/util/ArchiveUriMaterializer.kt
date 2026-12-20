package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/**
 * 第三方 content URI 的压缩包：先物化到私有文件再解压，全程不碰 provider 的 fd。
 * provider 死亡会连带杀 PJM；openFileDescriptor("r") 可能是不可 seek 的 pipe；
 * 权限随来源 Activity 结束失效。物化到 filesDir（与解压产物同卷）后 finally 删除。
 *
 * ### 物化失败必须报 FAILED，不能降级成 NOT_AN_ARCHIVE
 * 旧实现把这里的异常一律归为「不是压缩包」，调用方随即回滚半成品、把原压缩包当普通文件入库，
 * 失败计数不增加。截断的 zip、CRC 损坏、空间不足、provider 读不出来都属于「解压失败」，
 * 必须如实上报；只有 `extractArchive` 自己判定为 NOT_AN_ARCHIVE 时才算「名字像压缩包但内容不是」。
 */
internal object ArchiveUriMaterializer {
    private const val TAG = "ArchiveUriMaterializer"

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
                // 物化出的临时文件名是 ext_idx_<数字>.tmp_，没有原始扩展名。
                // 不能再把 temp 包装成 file:// 丢回 extractArchive 让它按 ".tmp_" 猜格式：
                // formatOf 对未知扩展名默认 ZIP，7z/RAR 会被当 ZIP 打开而必失败。
                // 格式优先按落盘文件的魔数判定（改名/错后缀也认得出），否则按原始压缩包名。
                val format = SevenZipUtils.sniffFormatOfFile(temp) ?: SevenZipUtils.formatOf(fileName)
                result =
                    SevenZipUtils.extractArchiveFile(
                        context = appContext,
                        file = temp,
                        displayName = fileName,
                        format = format,
                        password = password,
                        onStatus = onStatus,
                        onProgress = onProgress,
                        onEntry = onEntry,
                    )
            }
            result ?: SevenZipUtils.ExtractOutcome.NOT_AN_ARCHIVE
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            PjmLogger.w(TAG, "压缩包物化失败，按解压失败上报: $fileName (${e.javaClass.simpleName}: ${e.message})")
            SevenZipUtils.ExtractOutcome.FAILED
        }
    }
}
