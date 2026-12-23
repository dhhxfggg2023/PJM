package com.dhhxfggg.pjm.domain.util

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.WeakHashMap
import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KProperty

/**
 * 按 [Context] 实例隔离的 DataStore 委托 —— 替代 `preferencesDataStore(name)`。
 *
 * ### 为什么不直接用 `preferencesDataStore`
 * 那个委托把 DataStore 实例缓存在**委托对象自己**身上，与 Context 无关：
 * 进程里第一个取到它的 Context 用哪个文件目录，之后所有 Context 都拿到同一个实例。
 * 测试里每个测试类都会新建一个 Application，但委托仍然返回第一个测试类的那份 ——
 * 于是「上一个测试写的设置」会漏进下一个测试。
 *
 * 这正是 `app/build.gradle.kts` 里 `forkEvery = 1` 存在的原因：每个测试类单独起一个
 * JVM，把委托连同进程一起换掉。代价是每个类一次 JVM 启动 + Robolectric 初始化，
 * 实测占到整个单测阶段的大部分时间。
 *
 * 按 Context 实例缓存之后，测试拿到的是各自 Application 的 DataStore，
 * **进程内隔离就够了**，不再需要按测试类 fork。
 *
 * ### 生产行为不变
 * 线上只有一个 Application 实例，所以反复取到的仍是同一个 DataStore ——
 * 与 `preferencesDataStore` 的行为一致。
 *
 * ### 为什么键取 `applicationContext` 而不是 `thisRef`
 * Activity / ContextWrapper 只是 Application 的包装。按包装实例记，同一个文件会被
 * 建出多个 DataStore —— 而 DataStore 对同一文件只允许一个活跃实例，第二个直接抛。
 *
 * @param name 文件名（不含目录与 `.preferences_pb` 后缀）
 * @param corruptionHandler 读不懂文件时的降级处理器；各 Store 的必需项，
 *   理由见各自 Store 的类注释
 */
internal fun contextScopedDataStore(
    name: String,
    corruptionHandler: ReplaceFileCorruptionHandler<Preferences>? = null,
): ReadOnlyProperty<Context, DataStore<Preferences>> = ContextDataStoreDelegate(name, corruptionHandler)

private class ContextDataStoreDelegate(
    private val name: String,
    private val corruptionHandler: ReplaceFileCorruptionHandler<Preferences>?,
) : ReadOnlyProperty<Context, DataStore<Preferences>> {
    override fun getValue(
        thisRef: Context,
        property: KProperty<*>,
    ): DataStore<Preferences> = getOrCreateContextDataStore(thisRef, name, corruptionHandler)
}

/** 进程内按 (Application, 文件名) 唯一缓存的 DataStore registry（delegate 与备份恢复共用同一实例）。 */
private val sharedDataStores = WeakHashMap<Context, MutableMap<String, DataStore<Preferences>>>()

/** 获取或创建指定名称的进程唯一 DataStore（供全量恢复通过 `updateData` 原子替换偏好，不绕过文件锁）。 */
internal fun getOrCreateContextDataStore(
    context: Context,
    name: String,
    corruptionHandler: ReplaceFileCorruptionHandler<Preferences>? = null,
): DataStore<Preferences> {
    val key = context.applicationContext
    synchronized(sharedDataStores) {
        val map = sharedDataStores.getOrPut(key) { mutableMapOf() }
        map[name]?.let { return it }
        val store =
            PreferenceDataStoreFactory.create(
                corruptionHandler = corruptionHandler,
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                produceFile = { key.preferencesDataStoreFile(name) },
            )
        map[name] = store
        return store
    }
}
