package com.dhhxfggg.pjm.domain.util

import android.content.Context
import androidx.core.content.edit

/**
 * 解压密码记忆：用户成功解开一个加密压缩包后，把密码留下来，下次自动尝试。
 *
 * ### 为什么必须加密存储
 * 压缩包密码往往与用户其它账号的密码相同。明文写进 SharedPreferences 等于把用户密码
 * 摊在 root/备份/调试可读的位置。这里用 AndroidKeyStore 里不可导出的 AES 密钥加密，
 * 密文落盘、密钥留存在 TEE/StrongBox 中，应用数据被拷走也解不开。
 *
 * ### 密钥不可用时的态度
 * **宁可不记，也不明文落盘。** 没有硬件密钥库（极老设备/异常 ROM/单元测试环境）时
 * [isAvailable] 为 false，记住功能整体关闭：不写、不读、不自动尝试。
 * 绝不能退化成明文存储 —— 那样在用户完全不知情的情况下降低了安全性。
 */
object ArchivePasswordStore {
    private const val TAG = "ArchivePasswordStore"
    internal const val PREFS_FILE_NAME = "archive_password_store"
    private const val KEY_PAYLOADS = "payloads"
    private const val KEY_ENABLED = "enabled"

    private const val KEY_ALIAS = "pjm_archive_password_key"

    /** 最多记住多少个密码；超出按最久未使用淘汰 */
    internal const val MAX_ENTRIES = 12

    /**
     * 「读整表 → 改 → 写回」的互斥锁。
     *
     * remember / touch / clear 都是无锁的 read-modify-write：
     * 并发导入（MAX_PARALLEL_TASKS 2~4 路）同时命中并记忆密码时，
     * 两个线程会读到同一份旧表、各自改完再写回 —— 后写的那份把先写的那份整个覆盖掉，
     * 表现为「刚记住的密码又没了」（#49）。
     *
     * 用对象自身的锁而不是全局锁：只有这个 store 需要串行。
     */
    private val lock = Any()

    /** 密钥库是否可用；不可用时整个功能停用（见类注释） */
    private val keystoreAvailable: Boolean get() = KeystoreCipher.isAvailable()

    /**
     * 已保存密码是否可用。
     *
     * 关闭时既不写入新密码，也不参与自动尝试；已存的记录保留，用户重新打开即可恢复。
     */
    fun isEnabled(context: Context): Boolean = keystoreAvailable && prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        prefs(context).edit { putBoolean(KEY_ENABLED, enabled) }
    }

    /**
     * 记下一个成功用过的密码。
     *
     * 必须在「确实解开过内容」之后调用：把用户输错的密码记下来，下次会自动尝试它，
     * 表现为每次都先用错误密码试一遍，白白拖慢导入。
     */
    fun remember(
        context: Context,
        password: String,
    ) {
        if (password.isEmpty() || !isEnabled(context)) return
        runCatching {
            // 整段加锁：读表与写回之间不能有别的线程插进来（#49）
            synchronized(lock) {
                val entries = load(context).filterNot { it.password == password }
                val updated = (listOf(Entry(password, System.currentTimeMillis())) + entries).take(MAX_ENTRIES)
                save(context, updated)
            }
        }.onFailure { PjmLogger.w(TAG, "记住解压密码失败（不影响本次导入）", it) }
    }

    /**
     * 按最近使用顺序返回可尝试的密码。
     *
     * 顺序有意义：最近成功的排前面，常见场景第一次尝试就能命中，省掉逐个试错的耗时。
     */
    fun candidates(context: Context): List<String> {
        if (!isEnabled(context)) return emptyList()
        return runCatching { load(context).map { it.password } }
            .getOrElse {
                PjmLogger.w(TAG, "读取解压密码失败，本次不自动尝试", it)
                emptyList()
            }
    }

    /** 记录某个密码刚刚自动命中，把它挪到队首 */
    fun touch(
        context: Context,
        password: String,
    ) {
        runCatching {
            // 与 remember 共用同一把锁：两者的 read-modify-write 不能交叉（#49）
            synchronized(lock) {
                val entries = load(context)
                val hit = entries.firstOrNull { it.password == password } ?: return@synchronized
                val updated =
                    listOf(hit.copy(usedAt = System.currentTimeMillis())) + entries.filterNot { it.password == password }
                save(context, updated)
            }
        }.onFailure { PjmLogger.w(TAG, "更新密码使用时间失败", it) }
    }

    /** 清空全部已保存密码（设置页「清除已保存密码」） */
    fun clear(context: Context) {
        // 与 remember/touch 共用锁：清空不能与正在进行的写回交叉（#49）
        synchronized(lock) {
            prefs(context).edit { remove(KEY_PAYLOADS) }
        }
    }

    /** 已保存密码条数，供设置页显示 */
    fun size(context: Context): Int = runCatching { load(context).size }.getOrDefault(0)

    /**
     * 已保存密码的明细，按最近使用倒序。
     *
     * 设置页要让用户看见「到底存了哪几个密码」：只给一个数量、连内容都不给看，
     * 用户没法判断该不该清空，也不可能发现某次输错的密码被记了下来。
     */
    fun savedEntries(context: Context): List<SavedEntry> {
        if (!isEnabled(context)) return emptyList()
        return runCatching { load(context).map { SavedEntry(it.password, it.usedAt) } }
            .getOrElse {
                PjmLogger.w(TAG, "读取已保存密码明细失败", it)
                emptyList()
            }
    }

    /** 单条已保存密码：[password] 为明文（设置页展示用），[usedAt] 为最近一次命中的时间 */
    data class SavedEntry(
        val password: String,
        val usedAt: Long,
    )

    private data class Entry(
        val password: String,
        val usedAt: Long,
    )

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE)

    private fun load(context: Context): List<Entry> {
        val raw = prefs(context).getString(KEY_PAYLOADS, null) ?: return emptyList()
        val plain = decrypt(raw) ?: return emptyList()
        return plain
            .split('\n')
            .filter { it.isNotEmpty() }
            .mapNotNull { line ->
                val idx = line.indexOf('\t')
                if (idx <= 0) return@mapNotNull null
                val ts = line.substring(0, idx).toLongOrNull() ?: return@mapNotNull null
                Entry(line.substring(idx + 1), ts)
            }.sortedByDescending { it.usedAt }
    }

    private fun save(
        context: Context,
        entries: List<Entry>,
    ) {
        val plain = entries.joinToString("\n") { it.usedAt.toString() + "\t" + it.password }
        prefs(context).edit { putString(KEY_PAYLOADS, encrypt(plain)) }
    }

    private fun encrypt(plain: String): String = KeystoreCipher.seal(KEY_ALIAS, plain).orEmpty()

    private fun decrypt(payload: String): String? = KeystoreCipher.open(KEY_ALIAS, payload)
}
