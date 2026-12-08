package com.dhhxfggg.pjm.data.repository

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import java.util.concurrent.ConcurrentHashMap

/**
 * 分类列表内存缓存。
 *
 * 切换分类、重新进入文件库时先用缓存立即渲染，再由数据库的最新结果覆盖，
 * 避免每次都在数万行的查询上等待。
 *
 * 只缓存实体引用；超过 TTL 或数据版本变化即视为过期，
 * 避免入库、删除后长时间看到旧列表。
 */
object CategoryListCache {
    private const val TTL_MS = 45_000L

    private data class Entry(
        val at: Long,
        val version: Long,
        val files: List<FileEntity>,
    )

    private val cache = ConcurrentHashMap<String, Entry>()

    /** 取缓存的分类列表；不存在或已过期返回 null */
    fun get(category: String): List<FileEntity>? {
        val entry = cache[category] ?: return null
        // 命中过期条目时一并移除：只返回 null 不移除，会让每分类的整份列表被静态持有到进程结束
        val stale =
            entry.version != CabinetTasks.currentDataVersion() ||
                System.currentTimeMillis() - entry.at > TTL_MS
        if (stale) {
            cache.remove(category, entry)
            return null
        }
        return entry.files
    }

    /**
     * 写入分类列表，并顺带清理过期条目。
     *
     * @param version 这份列表是**在哪个数据版本下查出来的**。
     *   一次性查询（`getFilesByCategoryOnce`）必须在查询**之前**取版本号再传进来：
     *   查询完成后才取的话，查询期间发生过入库/删除（版本已 bump）时，
     *   这批「bump 之前查出的旧列表」会带上新版本号，[get] 判为新鲜 ——
     *   用户会在一段时间内看到已经删掉的文件，或者看不到刚导入的。
     *   默认值给当前版本，适用于**观察式**查询（Room 的 Flow）：
     *   它的每次发射本来就代表「此刻的库状态」。
     */
    fun put(
        category: String,
        files: List<FileEntity>,
        version: Long = CabinetTasks.currentDataVersion(),
    ) {
        // 写入时顺带清理全部分类的过期条目：过期条目若只在被 get 命中时移除，
        // 预热后再没人打开的分类会一直把整份列表留在内存里；分类数只有个位数，扫描代价可忽略
        sweep()
        cache[category] = Entry(System.currentTimeMillis(), version, files)
    }

    /**
     * 清理所有过期条目。
     *
     * ConcurrentHashMap 的迭代是弱一致的，遍历中 remove 安全；也就不需要 API 24+ 的 removeIf。
     */
    private fun sweep() {
        val now = System.currentTimeMillis()
        val version = CabinetTasks.currentDataVersion()
        for ((key, entry) in cache) {
            if (entry.version != version || now - entry.at > TTL_MS) {
                cache.remove(key, entry)
            }
        }
    }

    /** 清空全部缓存，数据变更后调用 */
    fun invalidate() {
        cache.clear()
    }
}
