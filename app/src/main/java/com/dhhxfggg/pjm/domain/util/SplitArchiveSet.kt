package com.dhhxfggg.pjm.domain.util

/**
 * 分卷压缩包的**命名识别与分组**（纯函数，不碰 IO）。
 *
 * ### 为什么要有这一层
 * 分卷压缩包在文件系统里是**多个平级文件**：`电影.zip.001`、`电影.zip.002`…，
 * 或 `资料.z01` + `资料.zip`，或 `专辑.part1.rar`、`专辑.part2.rar`。
 * 入库引擎按「一个 URI = 一个文件」处理，于是每一卷都被当成独立文件：
 * 扩展名是 `001` / `z01` / `rar`，前两者不在压缩包后缀表里 ——
 * 结果就是**分卷被原样塞进「其他」分类**，用户选中的明明是压缩包却解不开。
 *
 * 这一层只回答两个问题，不读写任何字节：
 * 1. 这个文件名是不是某个分卷集合里的一卷？（[parse]）
 * 2. 这一批文件名里，哪些属于同一集合、顺序是什么、够不够完整？（[groups]）
 *
 * 解压动作在 [SplitArchiveReader]，调用点在 [IngestionEngine]。
 *
 * ### 完整性为什么要单独判
 * 只有从第 1 卷开始、卷号连续、且末卷也在，拼接出来的字节流才是完整压缩包。
 * 缺中间任何一卷时拼出来的东西是坏的 —— 那种情况下**不能**假装解压：
 * 必须回退成「按普通文件入库」，让用户至少还能拿到自己选的这些文件。
 */
internal object SplitArchiveSet {
    /** 分卷的三种命名习惯。它们的拼接方式不同，不能混为一谈。 */
    enum class Style {
        /** `X.zip.001` / `X.7z.001`：把各卷字节按序直接连起来就是原文件 */
        NUMERIC_SUFFIX,

        /** `X.z01` + `X.z02` + … + `X.zip`：PKZIP 分卷，卷与卷之间带分卷标记 */
        PKZIP_SPAN,

        /** `X.part1.rar` / `X.part2.rar`：RAR 新式分卷，每卷有独立卷头 */
        RAR_PART,
    }

    /**
     * 一个分卷文件名拆出来的结果。
     *
     * @param base 集合键：同一集合的各卷 [base] 相同（含内层扩展名，如 `电影.zip`）
     * @param index 卷号，从 1 起；[Style.PKZIP_SPAN] 的末卷（`.zip`）用 [LAST_SPAN_INDEX]
     * @param inner 内层扩展名（小写）：`zip` / `7z` / `rar` / 空串（`X.001` 这种没有内层名）
     */
    data class Volume(
        val base: String,
        val index: Int,
        val style: Style,
        val inner: String,
    )

    /**
     * 一个分卷集合的规划结果。
     *
     * @param members 按卷序排列的**输入下标**（指向调用方传进 [groups] 的列表）
     * @param complete 卷号是否从 1 起连续、且末卷在场。false 时调用方只能按普通文件入库
     */
    data class Group(
        val style: Style,
        val base: String,
        val inner: String,
        val members: List<Int>,
        /** 与 [members] 同序的卷号（拼接时要靠它还原卷名） */
        val indexes: List<Int>,
        val complete: Boolean,
        /** 拼接后应该按哪种格式解压；`null` 表示按首卷魔数再判断 */
        val format: SevenZipUtils.ArchiveFormat?,
    )

    /** PKZIP 分卷末卷的卷号。取一个大到不会与真实卷号冲突的值，排序天然落在最后。 */
    const val LAST_SPAN_INDEX = 9999

    /** `X.zip.001`：三位数字卷号，三位是为了不和 `X.1`、`X.12` 这类普通文件名撞车 */
    private val NUMERIC = Regex("""^(.+)\.(\d{3})$""")

    /** `X.z01`（PKZIP 分卷的非末卷） */
    private val PKZIP_PART = Regex("""^(.+)\.z(\d{2})$""", RegexOption.IGNORE_CASE)

    /** `X.part1.rar` / `X.part01.7z` */
    private val RAR_PART = Regex("""^(.+)\.part(\d+)\.(rar|zip|7z)$""", RegexOption.IGNORE_CASE)

    /**
     * 把一批文件名分组。
     *
     * 只返回**至少两卷**的集合：一卷无从「分卷」，按普通文件走原路径。
     * 不完整的集合也会返回（`complete = false`），由调用方决定回退方式 ——
     * 这里不替调用方丢弃任何文件，否则用户选中的卷会凭空消失。
     */
    fun groups(fileNames: List<String>): List<Group> {
        if (fileNames.size < 2) return emptyList()
        // 末卷 `.zip` 只有和 `X.z01` 同时出现才算分卷：单独一个 `.zip` 就是普通压缩包
        val spanBases = HashSet<String>()
        fileNames.forEach { name ->
            PKZIP_PART.matchEntire(name)?.let { spanBases.add(it.groupValues[1]) }
        }

        val byKey = LinkedHashMap<Triple<Style, String, String>, MutableList<Pair<Int, Int>>>()
        fileNames.forEachIndexed { i, name ->
            val v = parse(name, spanBases) ?: return@forEachIndexed
            byKey.getOrPut(Triple(v.style, v.base, v.inner)) { mutableListOf() }.add(i to v.index)
        }

        return byKey.entries.mapNotNull { (key, members) ->
            // 单卷不成集合：留给普通入库路径（一个 `.z01` 或孤零零的 `X.zip.001` 都解不开，
            // 但也不该被这里吞掉）
            if (members.size < 2) return@mapNotNull null
            val sorted = members.sortedBy { it.second }
            val indexes = sorted.map { it.second }
            val contiguousFromOne = indexes.withIndex().all { (pos, index) -> index == pos + 1 }
            val format =
                when (key.third) {
                    "zip" -> SevenZipUtils.ArchiveFormat.ZIP
                    "7z" -> SevenZipUtils.ArchiveFormat.SEVEN_Z
                    "rar" -> SevenZipUtils.ArchiveFormat.RAR
                    else -> null
                }
            Group(
                style = key.first,
                base = key.second,
                inner = key.third,
                members = sorted.map { it.first },
                indexes = indexes,
                // PKZIP 分卷的末卷卷号是 LAST_SPAN_INDEX，天然不满足「连续」；
                // 它只要求前段 z01..zNN 连续、且末卷在场
                complete =
                    if (key.first == Style.PKZIP_SPAN) {
                        val spans = indexes.filter { it != LAST_SPAN_INDEX }
                        spans.withIndex().all { (pos, index) -> index == pos + 1 } &&
                            spans.isNotEmpty() &&
                            indexes.last() == LAST_SPAN_INDEX
                    } else {
                        contiguousFromOne
                    },
                format = format,
            )
        }
    }

    /**
     * 解析单个文件名。不像分卷时返回 null。
     *
     * @param knownSpanBases 已确认存在 `.z01` 的集合键。只有这些键下的 `.zip` 才被当成末卷 ——
     *   否则任何普通压缩包都会被当成「缺了前几卷的分卷」而拒绝解压。
     */
    fun parse(
        fileName: String,
        knownSpanBases: Set<String> = emptySet(),
    ): Volume? {
        // `.pjm` 容器（含 `X.pjm.N` 分卷）绝不参与分卷压缩包分组：
        // 它的每一卷都是**独立完整**的加密容器，单独解密即可，拼接反而会解坏。
        // 判定复用容器规则本身，避免这里出现第二套「什么算 pjm」的口径。
        if (FileUtils.isPjmFile(fileName)) return null
        RAR_PART.matchEntire(fileName)?.let {
            return Volume(
                base = it.groupValues[1],
                index = it.groupValues[2].toIntOrNull() ?: return null,
                style = Style.RAR_PART,
                inner = it.groupValues[3].lowercase(),
            )
        }
        PKZIP_PART.matchEntire(fileName)?.let {
            return Volume(
                base = it.groupValues[1],
                index = it.groupValues[2].toIntOrNull() ?: return null,
                style = Style.PKZIP_SPAN,
                inner = "zip",
            )
        }
        // 末卷 `X.zip`：仅当同批里出现了 `X.z01`
        if (fileName.lowercase().endsWith(".zip")) {
            val base = fileName.dropLast(4)
            if (base in knownSpanBases) {
                return Volume(base = base, index = LAST_SPAN_INDEX, style = Style.PKZIP_SPAN, inner = "zip")
            }
            return null
        }
        NUMERIC.matchEntire(fileName)?.let {
            val base = it.groupValues[1]
            val index = it.groupValues[2].toIntOrNull() ?: return null
            // 卷号必须从 001 起：`X.123` 这种三位数字更像普通文件名而不是分卷
            if (index < 1) return null
            return Volume(
                base = base,
                index = index,
                style = Style.NUMERIC_SUFFIX,
                // 内层扩展名只取字母数字（`X.001` 没有内层名，靠首卷魔数判断格式）
                inner = FileUtils.getFileExtension(base).lowercase(),
            )
        }
        return null
    }
}
