package com.dhhxfggg.pjm.domain.transfer

import java.io.File
import java.security.MessageDigest
import java.util.Properties

/**
 * 从电脑取回文件的稳定上传身份映射（独立 properties 小文件，不改 Room 表结构、不做数据库迁移）。
 *
 * 兼容铁律：
 * 1. 手机上原本就存在的文件、老版本已经取回到手机里的文件，在这个映射表里查不到记录，
 *    一律回退为历史规则（物理文件名去扩展名），跟旧版 App 的行为 100% 一致。
 * 2. 只有本版本之后从电脑取回落盘成功的文件才写入映射；优先继承电脑账本记录的原上传 ID，
 *    电脑账本查不到时退化为「分类+原名+大小+日期」的确定性哈希，保证以后每次重传都是同一个身份。
 * 3. 映射表损坏或丢失只影响「去重提示」，绝不删除或修改任何文件本体。
 */
class TransferIdentityStore(
    private val file: File,
) {
    private val lock = Any()
    private val values = LinkedHashMap<String, String>()

    @Volatile private var dirty = false

    @Volatile private var lastSaveAt = 0L

    init {
        synchronized(lock) { loadLocked() }
    }

    private fun loadLocked() {
        values.clear()
        if (!file.isFile || file.length() <= 0L) return
        runCatching {
            file.inputStream().buffered().use { stream ->
                val props = Properties().apply { load(stream) }
                for (k in props.stringPropertyNames()) values[k] = props.getProperty(k)
            }
        }
        dirty = false
    }

    fun get(relativePath: String): String? = synchronized(lock) { values[relativePath]?.takeIf { it.isNotBlank() } }

    @Synchronized
    fun rememberImported(
        relativePath: String,
        originUuid: String?,
        category: String,
        name: String,
        size: Long,
        date: String,
    ): String =
        synchronized(lock) {
            val cleanOrigin = originUuid?.trim()?.takeIf { it.isNotBlank() }
            val chosen =
                when {
                    !cleanOrigin.isNullOrBlank() -> cleanOrigin
                    values.containsKey(relativePath) -> values[relativePath] ?: fallbackUuid(category, name, size, date)
                    else -> fallbackUuid(category, name, size, date)
                }
            if (values[relativePath] != chosen) {
                values[relativePath] = chosen
                dirty = true
                val now = System.currentTimeMillis()
                if (now - lastSaveAt >= SAVE_THROTTLE_MS) saveLocked(now)
            }
            chosen
        }

    /** 批量操作结束时调用，确保最后一次落盘。 */
    fun flush() =
        synchronized(lock) {
            if (dirty) saveLocked(System.currentTimeMillis())
        }

    private fun saveLocked(nowMs: Long) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            val props = Properties()
            values.forEach { (k, v) -> props.setProperty(k, v) }
            tmp.outputStream().buffered().use { props.store(it, "PJM transfer stable ids (do not delete files if removed)") }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
            lastSaveAt = nowMs
            dirty = false
        }
    }

    companion object {
        private const val SAVE_THROTTLE_MS = 500L
        const val PART_FILE_SUFFIX = "\$TRANSFER_PART.part"
        const val STALE_PART_MAX_AGE_MS: Long = 7L * 24L * 60L * 60L * 1000L

        fun defaultUuidFromRelativePath(relativePath: String): String = relativePath.substringAfterLast('/').substringBeforeLast('.')

        /** 历史规则的完全等价实现：不得改变旧文件的上传身份。 */
        fun uuidForUpload(
            relativePath: String,
            store: TransferIdentityStore?,
        ): String = store?.get(relativePath)?.takeIf { it.isNotBlank() } ?: defaultUuidFromRelativePath(relativePath)

        fun fallbackUuid(
            category: String,
            name: String,
            size: Long,
            date: String,
        ): String = sha256Hex("pjm-import-v1|$category|$name|$size|$date").take(32)

        fun partFileFor(
            partDir: File,
            category: String,
            date: String,
            name: String,
            expectedSize: Long,
        ): File = File(partDir, sha256Hex("pjm-part-v1|$category|$date|$name|$expectedSize").take(32) + PART_FILE_SUFFIX)

        /** 只清理超过保留期的未完成下载分片，绝不碰正在下载或刚中断不久的分片与其它文件。 */
        fun cleanupStaleDownloadParts(
            dir: File,
            maxAgeMs: Long,
            nowMs: Long = System.currentTimeMillis(),
        ): Int {
            var removed = 0
            val files = dir.listFiles() ?: return 0
            for (f in files) {
                if (!f.isFile || !f.name.endsWith(PART_FILE_SUFFIX)) continue
                if (nowMs - f.lastModified() <= maxAgeMs) continue
                if (f.delete()) removed++
            }
            return removed
        }

        @Volatile private var cachedStore: TransferIdentityStore? = null

        @Volatile private var cachedStamp: Long = Long.MIN_VALUE

        /** 供手机服务端清单使用：按原上传 ID 输出 u，查不到映射则回退历史规则（与手机 push 的 uuid 一致）。 */
        fun originUuidFor(
            cabinetRoot: File,
            relativePath: String,
        ): String {
            val mapFile = File(cabinetRoot.parentFile, "pjm_transfer_ids.properties")
            val stamp = if (mapFile.isFile) mapFile.lastModified() else 0L
            if (cachedStore == null || stamp != cachedStamp) {
                synchronized(this) {
                    if (cachedStore == null || stamp != cachedStamp) {
                        cachedStore = TransferIdentityStore(mapFile)
                        cachedStamp = stamp
                    }
                }
            }
            return uuidForUpload(relativePath, cachedStore)
        }

        fun sha256Hex(text: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        fun manifestMetaJson(
            entity: com.dhhxfggg.pjm.data.model.FileEntity,
            cabinetRoot: File,
            escape: (String) -> String,
        ): String {
            val u = originUuidFor(cabinetRoot, entity.relativePath)
            return ",\"m\":" + entity.lastModified + ",\"i\":" + entity.importedAt + ",\"u\":\"" + escape(u) + "\",\"c\":\"" + escape(entity.category) + "\"}"
        }
    }
}
