package com.dhhxfggg.pjm.domain.util

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.dhhxfggg.pjm.domain.shizuku.ShizukuBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 入库后删除源文件的多通道执行器。
 *
 * ### 为什么不只调 `MediaStore.createDeleteRequest` / `contentResolver.delete`
 * 1. **所有文件访问权限（MANAGE_EXTERNAL_STORAGE）只对直接文件路径（File API）生效**，
 *    对 `content://media/...` 的删除请求仍会弹系统授权框；
 * 2. 分享来源（Telegram、QQ 等）的 URI 是 `FileProvider`，query 没有 `_data` 列，
 *    且文件未被 MediaStore 索引，`createDeleteRequest` 反查不到 MediaStore URI 会静默返回 null；
 * 3. 文件位于其它应用的 `Android/data/<pkg>` 下时，AOSP 的 `StorageManager` 挂载模式对普通 App
 *    仍是 `MOUNT_MODE_EXTERNAL_DEFAULT`（非 `ANDROID_WRITABLE`），即使开了「所有文件访问」
 *    普通 `File.delete()` 也会被 FUSE 拒绝 —— 这时只能靠 **SAF 授权树** 或 **特权通道（内置 shell / Shizuku）** 删除。
 *
 * 因此本类按「零弹窗直删 → SAF 授权树 → 特权通道 → SAF document → provider 自身删除」依次尝试，
 * **最后以磁盘/回查存在性为准**，绝不把「没抛异常但文件还在」当成已删除。
 */
internal object OriginalFileDeleter {
    class Result(
        val deleted: List<Uri>,
        val remaining: List<Uri>,
    ) {
        val allDeleted: Boolean get() = remaining.isEmpty()
    }

    suspend fun deleteDirectly(
        context: Context,
        uris: List<Uri>,
        resolvePath: (Uri) -> String? = { resolveRealPath(context, it) },
        hasAllFilesAccess: () -> Boolean = { PermissionManager.hasAllFilesAccess(context) },
        isPrivilegedAvailable: suspend () -> Boolean = {
            ShizukuBridge.isAvailable() || ShizukuBridge.isEmbeddedAvailable(context)
        },
        privilegedDelete: suspend (String) -> Boolean = { path -> ShizukuBridge.deletePath(context, path) },
        safTreeDelete: suspend (String) -> Boolean = { path ->
            SafTreeDeleteSupport.deleteViaPersistedTrees(context, path)
        },
        providerDelete: (Uri) -> Boolean = { u ->
            context.contentResolver.delete(u, null, null) > 0
        },
        isSafDocument: (Uri) -> Boolean = { u ->
            DocumentsContract.isDocumentUri(context, u)
        },
        safDocumentDelete: (Uri) -> Boolean = { u ->
            DocumentsContract.deleteDocument(context.contentResolver, u)
        },
        existsAtPath: (String) -> Boolean = { p -> File(p).exists() },
        uriStillExists: (Uri) -> Boolean = { u -> FileUtils.uriStillExists(context, u) },
    ): Result =
        withContext(Dispatchers.IO) {
            val deleted = mutableListOf<Uri>()
            val remaining = mutableListOf<Uri>()
            val allFiles = runCatching { hasAllFilesAccess() }.getOrDefault(false)
            for (uri in uris) {
                val path = runCatching { resolvePath(uri) }.getOrNull()?.takeIf { it.isNotBlank() }
                val goneByPath = { path != null && !runCatching { existsAtPath(path) }.getOrDefault(true) }

                // 1. 直接 File 删除：全盘访问开启、或文件属于本应用/公共可写路径时直接生效，无需弹窗。
                if (path != null && (allFiles || uri.scheme == "file")) {
                    runCatching { File(path).delete() }
                    if (goneByPath()) {
                        deleted.add(uri)
                        continue
                    }
                }

                // 2. SAF 授权树删除：已持久化的存储根/Android/data/<pkg> 授权树可直接删除其下文档，
                //    权限来自用户此前对系统 SAF 弹窗的显式授权，本次删除无需再弹框。
                if (path != null && runCatching { safTreeDelete(path) }.getOrDefault(false) && goneByPath()) {
                    deleted.add(uri)
                    continue
                }

                // 3. 特权通道（内置 shell 服务 / Shizuku，shell 身份带 ext_data_rw 组权限）：
                //    专门处理 Android/data/<其它包> 下 File API 与 SAF 都删不掉的场景。
                if (path != null && runCatching { isPrivilegedAvailable() }.getOrDefault(false)) {
                    runCatching { privilegedDelete(path) }
                    if (goneByPath()) {
                        deleted.add(uri)
                        continue
                    }
                }

                // 4. 原 URI 本身是 SAF document URI：直接对原 URI 调 deleteDocument
                if (isSafDocument(uri)) {
                    val ok = runCatching { safDocumentDelete(uri) }.getOrDefault(false)
                    val stillThere =
                        if (path != null) {
                            runCatching { existsAtPath(path) }.getOrDefault(!ok)
                        } else {
                            runCatching { uriStillExists(uri) }.getOrDefault(true)
                        }
                    if (ok && !stillThere) {
                        deleted.add(uri)
                        continue
                    }
                }

                // 5. provider 自身删除（MediaStore、已授权写权限的 provider）
                if (uri.scheme == "content") {
                    runCatching { providerDelete(uri) }
                }
                val stillExists =
                    if (path != null) {
                        runCatching { existsAtPath(path) }.getOrDefault(false) ||
                            runCatching { uriStillExists(uri) }.getOrDefault(false)
                    } else {
                        runCatching { uriStillExists(uri) }.getOrDefault(true)
                    }
                if (stillExists) remaining.add(uri) else deleted.add(uri)
            }
            Result(deleted, remaining)
        }

    /**
     * 解析 content/file URI 对应的底层真实路径：
     * 1. `file://` 直接取路径；
     * 2. SAF documentId 为 `primary:...` 时直接按存储根还原路径；
     * 3. `_data` 查询（仅在游标确实有非空 `_data` 列时读取，杜绝 0 列 CursorWindow 报错）；
     * 4. 打开只读文件描述符后读 `/proc/self/fd/<fd>` 符号链接（FileProvider 不提供 `_data` 时的通用兜底）。
     */
    fun resolveRealPath(
        context: Context,
        uri: Uri,
    ): String? {
        if (uri.scheme == "file") return uri.path?.takeIf { it.isNotBlank() }
        if (uri.scheme != "content") return null

        pathFromDocumentId(uri)?.let { return it }

        runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) {
                    val p = c.getString(idx)
                    if (!p.isNullOrBlank() && p.startsWith("/")) return p
                }
            }
        }

        return pathFromFileDescriptor(context, uri)
    }

    /**
     * 通过已打开文件的 `/proc/self/fd` 符号链接获取真实路径。
     * 解析失败或指向非外部存储路径（如管道、内存 fd、cache 副本）时返回 null。
     */
    internal fun pathFromFileDescriptor(
        context: Context,
        uri: Uri,
        readLink: (String) -> String? = { fdPath ->
            runCatching { android.system.Os.readlink(fdPath) }.getOrNull()
        },
        openFd: (Uri) -> android.os.ParcelFileDescriptor? = { u ->
            context.contentResolver.openFileDescriptor(u, "r")
        },
    ): String? {
        val pfd = runCatching { openFd(uri) }.getOrNull() ?: return null
        pfd.use { fd ->
            val link = runCatching { readLink("/proc/self/fd/" + fd.fd) }.getOrNull() ?: return null
            val clean = link.removeSuffix(" (deleted)")
            if (!clean.startsWith("/storage/") && !clean.startsWith("/sdcard/") && !clean.startsWith("/mnt/")) return null
            return clean
        }
    }

    private fun pathFromDocumentId(uri: Uri): String? =
        runCatching {
            val docId = DocumentsContract.getDocumentId(uri) ?: return@runCatching null
            val colon = docId.indexOf(':')
            if (colon < 0) return@runCatching null
            val volume = docId.substring(0, colon)
            val rel = docId.substring(colon + 1).trimStart('/')
            when {
                volume == "primary" && rel.isNotEmpty() -> "/storage/emulated/0/$rel"
                volume == "primary" -> "/storage/emulated/0"
                volume.startsWith("emulated") -> {
                    val userId = volume.removePrefix("emulated").toIntOrNull() ?: 0
                    if (rel.isEmpty()) "/storage/emulated/$userId" else "/storage/emulated/$userId/$rel"
                }
                else -> null
            }
        }.getOrNull()

    /**
     * 把外部存储绝对路径映射到已授权 SAF 树的子 document URI：
     * 仅当该路径位于 `treeUri` 对应的目录树内时返回非 null。
     */
    internal fun treeRootAbsolutePath(treeDocumentId: String): String? {
        val colon = treeDocumentId.indexOf(':')
        if (colon < 0) return null
        val volume = treeDocumentId.substring(0, colon)
        val rootRel = treeDocumentId.substring(colon + 1).trimEnd('/')
        val base =
            when {
                volume == "primary" -> "/storage/emulated/0"
                volume.startsWith("emulated") -> {
                    val userId = volume.removePrefix("emulated").toIntOrNull() ?: return null
                    "/storage/emulated/$userId"
                }
                else -> return null
            }
        return if (rootRel.isEmpty()) base else "$base/$rootRel"
    }

    fun buildDocumentUriForPath(
        treeUri: Uri,
        absolutePath: String,
    ): Uri? =
        runCatching {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri) ?: return@runCatching null
            val rootAbs = treeRootAbsolutePath(treeDocId) ?: return@runCatching null
            val normPath = absolutePath.replace('\\', '/').trimEnd('/')
            if (normPath != rootAbs && !normPath.startsWith(rootAbs + "/")) return@runCatching null
            val relUnderRoot = if (normPath == rootAbs) "" else normPath.removePrefix(rootAbs + "/")
            val targetDocId =
                when {
                    relUnderRoot.isEmpty() -> treeDocId
                    treeDocId.endsWith(":") -> treeDocId + relUnderRoot
                    else -> "$treeDocId/$relUnderRoot"
                }
            DocumentsContract.buildDocumentUriUsingTree(treeUri, targetDocId)
        }.getOrNull()
}

/**
 * 通过已持久化的 SAF 授权树删除目标路径（不弹任何新授权框）。
 */
internal object SafTreeDeleteSupport {
    suspend fun deleteViaPersistedTrees(
        context: Context,
        absolutePath: String,
        treeUris: List<Uri> =
            context.contentResolver.persistedUriPermissions
                .filter { it.isWritePermission }
                .map { it.uri },
        deleteDocument: (Uri) -> Boolean = { u ->
            DocumentsContract.deleteDocument(context.contentResolver, u)
        },
        walkDeleteByName: (Uri, String) -> Boolean = { tree, rel ->
            deleteByWalkingTree(context.contentResolver, tree, rel)
        },
    ): Boolean =
        withContext(Dispatchers.IO) {
            for (tree in treeUris) {
                val docUri = OriginalFileDeleter.buildDocumentUriForPath(tree, absolutePath) ?: continue
                if (runCatching { deleteDocument(docUri) }.getOrDefault(false)) return@withContext true
                val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: continue
                val relUnderRoot = relativePathUnderTree(treeDocId, absolutePath) ?: continue
                if (runCatching { walkDeleteByName(tree, relUnderRoot) }.getOrDefault(false)) return@withContext true
            }
            false
        }

    internal fun relativePathUnderTree(
        treeDocumentId: String,
        absolutePath: String,
    ): String? {
        val rootAbs = OriginalFileDeleter.treeRootAbsolutePath(treeDocumentId) ?: return null
        val norm = absolutePath.replace('\\', '/').trimEnd('/')
        if (!norm.startsWith(rootAbs + "/")) return null
        return norm.removePrefix(rootAbs + "/")
    }

    private fun deleteByWalkingTree(
        resolver: ContentResolver,
        treeUri: Uri,
        relativePath: String,
    ): Boolean {
        val segments = relativePath.split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return false
        var childrenUri =
            DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
        var targetDocUri =
            DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
        for (name in segments) {
            val nextDocId = findChildDocumentId(resolver, childrenUri, name) ?: return false
            childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, nextDocId)
            targetDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, nextDocId)
        }
        return runCatching { DocumentsContract.deleteDocument(resolver, targetDocUri) }.getOrDefault(false)
    }

    private fun findChildDocumentId(
        resolver: ContentResolver,
        childrenUri: Uri,
        displayName: String,
    ): String? =
        runCatching {
            resolver
                .query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    ),
                    null,
                    null,
                    null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        if (c.getString(1) == displayName) return@use c.getString(0)
                    }
                    null
                }
        }.getOrNull()
}
