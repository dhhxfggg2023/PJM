package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.data.model.FileEntity
import java.io.File

/**
 * 资源柜在应用私有目录中的路径布局。
 *
 * 布局为 `filesDir/pjm_vault/<category>/<UUID>.<ext>`；relativePath 是相对 `pjm_vault`
 * 的路径（如 `pjm/xxx.pjm.1`），数据库索引只存这个相对路径。
 */
object CabinetPaths {
    /** 资源柜根目录名（相对 filesDir） */
    const val CABINET_ROOT = "pjm_vault"

    /**
     * 已确认存在的目录路径集合。目录只会被清空文件、不会被删除，因此进程内只需
     * exists()/mkdirs() 一次；列表滚动时每个条目都会走这里，每次 stat 在 FUSE 上可达毫秒级。
     */
    private val ensuredDirs =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet<String>()

    private fun ensureDir(dir: File): File {
        // mkdirs() 的返回值必须检查（#25/#40）：
        // 不能只看「加进集合没有」就不再管这个目录。
        // 一次 mkdirs 失败（空间不足 / IO 错误）后，该路径会永久留在集合里，
        // 后续所有写入都指向不存在的目录，直到进程重启才自愈。
        // 因此创建失败就不把它记进集合，下次调用会重试；
        // 且创建失败时明确抛异常 —— 写入一个不存在的目录必然失败，
        // 早点报错比事后「文件不见了」好排查。
        val path = dir.absolutePath
        // 必须先创建、成功后才登记。旧写法先把路径放进集合、再 mkdirs：
        // 并发的第二个调用看到「已在集合里」就直接返回，但第一个调用可能
        // 还没把目录建出来 —— 它随即写文件，得到 FileNotFoundException。
        // 这正是两个同名分类文件并发导入时「随机少一条」的来源。
        synchronized(ensuredDirs) {
            if (ensuredDirs.contains(path)) return dir
            if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
                throw java.io.IOException("无法创建目录: " + path)
            }
            ensuredDirs.add(path)
            return dir
        }
    }

    /** cabinet 根目录（filesDir/pjm_vault），首次使用时创建 */
    fun cabinetRoot(context: Context): File = ensureDir(File(context.filesDir, CABINET_ROOT))

    /** 分类目录（filesDir/pjm_vault/<category>），首次使用时创建 */
    fun getCategoryDir(
        context: Context,
        category: String,
    ): File = ensureDir(File(context.filesDir, "$CABINET_ROOT/$category"))

    /** 由实体定位磁盘文件（相对 pjm_vault 解析，越界抛 [java.io.IOException]） */
    fun getFileFromEntity(
        context: Context,
        entity: FileEntity,
    ): File = getFileByRelativePath(context, entity.relativePath)

    /**
     * 由相对路径定位磁盘文件。
     *
     * ### 为什么这里要校验越界
     * `File(root, relativePath)` 是**裸拼接**：传进 `"../../databases/pjm.db"`
     * 时 `File` 不会消解 `..`，但后续的 `exists()` / `readBytes()` 会 ——
     * 于是读到的可能是聊天数据库、凭据文件、日志。
     *
     * 库里的 `relativePath` 由 [getRelativePath] 生成，是受控的；
     * 但这个函数是**公开 API**，安全性不该外包给「调用方保证参数合法」这个不成文约定。
     * 越界直接抛异常：宁可不读，也不能读错地方。
     */
    fun getFileByRelativePath(
        context: Context,
        relativePath: String,
    ): File {
        val root = cabinetRoot(context).canonicalFile
        val target = File(root, relativePath).canonicalFile
        if (target != root && !target.path.startsWith(root.path + File.separator)) {
            throw java.io.IOException("路径越出资源柜，拒绝访问: $relativePath")
        }
        return target
    }

    /**
     * 磁盘文件 → 相对 pjm_vault 的路径（供数据库索引）。
     *
     * 必须校验文件确实在 cabinet 根目录下（#26）：
     * 直接 removePrefix 是不行的 —— 文件不在 cabinetRoot 下时 removePrefix 原样返回**绝对路径**，
     * 写进库后 `File(cabinetRoot, 绝对路径)` 会直接跳到该绝对路径（Java 语义），
     * 等于索引越界：库里那条记录指向磁盘上任意位置。
     */
    fun getRelativePath(
        context: Context,
        file: File,
    ): String {
        val root = cabinetRoot(context).absolutePath
        val path = file.absolutePath
        if (!path.startsWith(root + File.separator)) {
            throw java.io.IOException("文件不在资源柜目录内，拒绝索引: " + path)
        }
        return path.removePrefix(root).trimStart(File.separatorChar)
    }

    /**
     * 生成入库目标路径。
     *
     * - 图片：`PJM_yyyyMMdd_HHmmssSSS.ext`（精确到毫秒），不暴露原始文件名
     * - 其他类型：保留原始文件名，再追加 UUID 尾缀
     *
     * @param importedAt 入库时间；命名与 entity.importedAt 必须用同一个时间戳
     */
    fun getNextCabinetPath(
        context: Context,
        category: String,
        originalName: String,
        importedAt: Long = System.currentTimeMillis(),
    ): File {
        val dir = getCategoryDir(context, category)
        val safeName = safeFileName(originalName)
        // 保留原始大小写的扩展名：FileUtils.getFileExtension 会小写化，并把 .pjm.1 归成 "pjm"。
        // 只丢弃明显不是扩展名的超长尾巴（>32 字符），其余原样保留；
        // 否则全量同步按磁盘名取扩展名时会得到带 UUID 的错误值，导致分类与 isImage 误判。
        val extension = safeName.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 32 }.orEmpty()
        val suffix = if (extension.isEmpty()) "" else "." + extension
        val base =
            if (category == CabinetCategories.CAT_IMAGES) {
                // 保留到毫秒（take(18) = yyyyMMdd_HHmmssSSS）：只截到秒时，同一秒内入库的两张图
                // 会生成完全相同的「时间部分」，而物理名只靠末尾 16 位 UUID 区分 ——
                // 全量同步按磁盘名重建索引、导出/分享按显示名落盘时，
                // 同秒入库的图片于是得到同名文件，互相覆盖。
                "PJM_" + CabinetNaming.formatReadable(importedAt)
            } else {
                if (extension.isEmpty()) safeName else safeName.dropLast(extension.length + 1).ifBlank { "file" }
            }
        // 物理文件名一律追加 UUID，消除并发同名导入的竞态：
        // 以 exists() 轮询重名后缀时，IngestionEngine 的并发导入会让两个同名文件同时判定
        // 不存在、拿到同一目标路径，后写入者的 rename 覆盖先写入者，最终静默丢文件。
        // FileEntity.name 仍保存可读原名（显示名由 FileUtils.normalizedDisplayName 处理），
        // 依赖物理名的判断（isImageFile / extension）只看扩展名，不受 UUID 影响。
        val uuidTail =
            "_" +
                java.util.UUID
                    .randomUUID()
                    .toString()
                    .replace("-", "")
                    .take(16)
        // ext4/FUSE 单文件名硬上限 255 字节：物理名 = base + _UUID(17B) + 扩展名。
        // base 若不按 UTF-8 字节截断，中文名超过约 65 字就会 ENAMETOOLONG 导致整个文件无法入库。
        val suffixBudget = uuidTail.toByteArray(Charsets.UTF_8).size + suffix.toByteArray(Charsets.UTF_8).size
        val maxBaseBytes = (240 - suffixBudget).coerceAtLeast(32)
        val boundedBase =
            if (base.toByteArray(Charsets.UTF_8).size <= maxBaseBytes) {
                base
            } else {
                val sb = StringBuilder()
                var used = 0
                var i = 0
                while (i < base.length) {
                    val cp = base.codePointAt(i)
                    val piece = String(Character.toChars(cp))
                    val len = piece.toByteArray(Charsets.UTF_8).size
                    if (used + len > maxBaseBytes) break
                    sb.append(piece)
                    used += len
                    i += Character.charCount(cp)
                }
                sb.toString()
            }
        return File(dir, boundedBase + uuidTail + suffix)
    }

    /** 去掉路径分隔符与控制字符，避免原始文件名把文件写到目录之外 */
    private fun safeFileName(name: String): String {
        val cleaned =
            name
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[\\u0000-\\u001f:*?\"<>|]"), "_")
                .trim()
        return cleaned.ifBlank { "unnamed" }
    }
}
