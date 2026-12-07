package com.dhhxfggg.pjm.domain.util

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.ui.navigation.NavTabPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 设置库。
 *
 * ### 为什么必须挂损坏处理器
 * DataStore 遇到读不懂的文件会抛 [androidx.datastore.core.CorruptionException]
 * —— 这是**普通异常**，而设置流是全应用的地基（MainActivity、各 ViewModel 都在收集），
 * 它一抛就是未捕获异常 → 进程直接死。实测日志里出现过
 * `CorruptionException: Value not set.`，表现是「应用一打开就闪退」，
 * 而用户什么都没做错（断电、磁盘写满、进程被杀在写入中间都能造出这种文件）。
 *
 * 换成默认值重启的代价是「设置回到出厂」，比「应用打不开」小得多；
 * 而且 [getSettingsFlow] 里本来就有 IOException 的降级路径，
 * 这里补上的是损坏（读得懂结构、但内容非法）这一支。
 */
private val Context.dataStore by preferencesDataStore(
    name = "app_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 应用设置的唯一持久化入口，基于 DataStore Preferences。
 *
 * [settings] 是界面观察的设置流；写入按类型分成若干 updateXxx 方法，
 * 键定义集中在 companion 中，与 [Settings] 里的键名常量一一对应。
 */
@Singleton
class SettingsManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        /**
         * 本类实际操作的那一个 DataStore。
         *
         * ### 为什么留一个可替换的入口
         * `Context.dataStore` 是**进程级单例**（委托属性），同一进程里所有
         * `SettingsManager(app)` 共享同一个实例、同一条写队列。单测里这会造成
         * 用例之间的污染：前一个用例被 `shutdownNow()` 中断时，它的 DataStore
         * 写还挂在队列里，后续用例的 `edit{}` 就被永久堵住。
         *
         * 表现是「时长正好卡满超时」而不是「慢」——
         * 实测 `knownSettingKeyIsActuallyPersisted` 卡满 60.088s，
         * 紧邻的 `successfulDeletePostsNoWarningNotice` 卡满 10.027s，
         * 正好等于各自的上限。`forkEvery = 1` 只隔离测试**类**，隔离不了类内用例。
         *
         * 测试通过 [useDataStoreForTest] 换成独立文件名的实例即可互不影响。
         */
        private var store: DataStore<Preferences> = context.dataStore

        /** 仅供测试：换成独立的 DataStore 实例，避免进程级单例在用例间串污染 */
        internal fun useDataStoreForTest(replacement: DataStore<Preferences>) {
            store = replacement
        }

        companion object {
            /** 日志标签 */
            private const val TAG = "SettingsManager"

            /**
             * 生产代码在**不持有 [SettingsManager] 实例**时读取设置用。
             *
             * 只给 [IngestionEngine] 这类 `object` 用：它没有注入点，
             * 没法从构造参数拿到实例。返回值就是进程级单例 DataStore，
             * 与所有 `SettingsManager` 实例操作的是同一份数据。
             */
            fun productionStore(context: Context): DataStore<Preferences> = context.dataStore

            val KEY_THEME = stringPreferencesKey(Settings.KEY_THEME)
            val KEY_DYNAMIC_COLOR = booleanPreferencesKey(Settings.KEY_DYNAMIC_COLOR)
            val KEY_CUSTOM_BACKGROUND_ENABLED = booleanPreferencesKey(Settings.KEY_CUSTOM_BACKGROUND_ENABLED)
            val KEY_CUSTOM_BACKGROUND_URI = stringPreferencesKey(Settings.KEY_CUSTOM_BACKGROUND_URI)
            val KEY_BACKGROUND_OPACITY = floatPreferencesKey(Settings.KEY_BACKGROUND_OPACITY)
            val KEY_GLOBAL_UI_SCALE = floatPreferencesKey(Settings.KEY_GLOBAL_UI_SCALE)

            // 标记一次性数据迁移是否已完成
            val KEY_MIGRATION_DONE = booleanPreferencesKey("migration_done")

            // 容器命名规范化迁移 v2（毫秒时间戳转可读时间戳，单卷补 .1）：
            // 独立于 KEY_MIGRATION_DONE，旧迁移已置位时本次仍会执行一次
            val KEY_PJM_NAMING_MIGRATION_V2 = booleanPreferencesKey("pjm_naming_migration_v2_done")

            val KEY_FILE_VIEW_MODE = stringPreferencesKey(Settings.KEY_FILE_VIEW_MODE)
            val KEY_GRID_SPAN_COUNT = intPreferencesKey(Settings.KEY_GRID_SPAN_COUNT)
            val KEY_AUTO_DELETE_ORIGINAL = booleanPreferencesKey(Settings.KEY_AUTO_DELETE_ORIGINAL)
            val KEY_ARCHIVE_AUTO_EXTRACTION = booleanPreferencesKey(Settings.KEY_ARCHIVE_AUTO_EXTRACTION)
            val KEY_BILI_ROOT_URI = stringPreferencesKey(Settings.KEY_BILI_ROOT_URI)
            val KEY_BILI_AUTO_DELETE = booleanPreferencesKey(Settings.KEY_BILI_AUTO_DELETE)
            val KEY_BILI_MERGED_AUTO_DELETE = booleanPreferencesKey(Settings.KEY_BILI_MERGED_AUTO_DELETE)
            val KEY_PREDICTIVE_BACK = booleanPreferencesKey(Settings.KEY_PREDICTIVE_BACK)
            val KEY_DISCOVERY_DEFAULT_MODE = stringPreferencesKey(Settings.KEY_DISCOVERY_DEFAULT_MODE)
            val KEY_COVER_ENABLED = booleanPreferencesKey(Settings.KEY_COVER_ENABLED)
            val KEY_COVER_REFRESH = stringPreferencesKey(Settings.KEY_COVER_REFRESH)

            /** 被收起的底部页签 id（逗号分隔，见 NavTab.id） */
            val KEY_HIDDEN_NAV_TABS = stringPreferencesKey(Settings.KEY_HIDDEN_NAV_TABS)

            /**
             * 把 DataStore 里的偏好读成设置快照，未写入的键取默认值。
             *
             * 必须挂 [catch]：DataStore 的 IO 失败（磁盘满、文件损坏）会抛 IOException，
             * 而设置流是全应用的地基 —— 它一抛，MainActivity 的 collectAsStateWithLifecycle、
             * 各 ViewModel 的 stateIn 上游全部终止，未捕获异常直接终止进程，应用完全打不开。
             * 这里把 IOException 降级成「空偏好」（即全部默认值），其余异常照常上抛。
             *
             * @param store 要读的 DataStore。由调用方传入而不是直接读 `context.dataStore`：
             *   后者是进程级单例，测试无法替换（见 [SettingsManager.store] 的注释）。
             */
            fun getSettingsFlow(store: DataStore<Preferences>): Flow<Settings.AppSettings> =
                store.data
                    .catch { e ->
                        if (e is IOException) {
                            PjmLogger.w(TAG, "读取设置失败，回落为默认值", e)
                            emit(emptyPreferences())
                        } else {
                            throw e
                        }
                    }.map { preferences ->
                        Settings.AppSettings(
                            theme = preferences[KEY_THEME] ?: "system",
                            // 动态取色默认关闭：默认开启时整站配色由壁纸决定，
                            // 而项目自己那套蓝色设计（主色/描边/卡片层级）就全部失效。
                            // 实测后果很具体：模拟器上没有 Monet 数据源时回退成
                            // Material 默认紫灰色板，输入框与按钮的边框变成中性灰，
                            // 夹在浅蓝界面里既不合群、也让「边框太明显」这个问题无从收敛 ——
                            // 色值根本不来自项目。要壁纸取色的用户可以自己打开。
                            isDynamicColorEnabled = preferences[KEY_DYNAMIC_COLOR] ?: false,
                            isCustomBackgroundEnabled = preferences[KEY_CUSTOM_BACKGROUND_ENABLED] ?: false,
                            customBackgroundUri = preferences[KEY_CUSTOM_BACKGROUND_URI],
                            backgroundOpacity = preferences[KEY_BACKGROUND_OPACITY] ?: 1.0f,
                            globalUiScale = preferences[KEY_GLOBAL_UI_SCALE] ?: 1.0f,
                            fileViewMode = preferences[KEY_FILE_VIEW_MODE] ?: "grid",
                            gridSpanCount = preferences[KEY_GRID_SPAN_COUNT] ?: 2,
                            autoDeleteOriginal = preferences[KEY_AUTO_DELETE_ORIGINAL] ?: false,
                            isArchiveAutoExtractionEnabled = preferences[KEY_ARCHIVE_AUTO_EXTRACTION] ?: true,
                            isMigrationDone = preferences[KEY_MIGRATION_DONE] ?: false,
                            biliRootUri = preferences[KEY_BILI_ROOT_URI],
                            biliAutoDelete = preferences[KEY_BILI_AUTO_DELETE] ?: false,
                            biliMergedAutoDelete = preferences[KEY_BILI_MERGED_AUTO_DELETE] ?: false,
                            predictiveBackEnabled = preferences[KEY_PREDICTIVE_BACK] ?: true,
                            discoveryDefaultMode = preferences[KEY_DISCOVERY_DEFAULT_MODE] ?: "bili_videos",
                            coverEnabled = preferences[KEY_COVER_ENABLED] ?: true,
                            coverRefresh = preferences[KEY_COVER_REFRESH] ?: "each",
                            // 空串与缺省都按「什么都没收起」处理：split 空串会得到 [""]，
                            // 直接 toSet() 会把一个空 id 塞进去，虽然不影响可见性判定但会污染设置快照。
                            // 再经 sanitize 收敛：老版本允许隐藏设置页，那些用户带着坏值升级上来后
                            // 必须在读取时就剔除，否则设置页开关会显示成「已关闭」却又真实可见。
                            hiddenNavTabs =
                                NavTabPolicy.sanitize(
                                    preferences[KEY_HIDDEN_NAV_TABS]
                                        ?.split(',')
                                        ?.map { it.trim() }
                                        ?.filter { it.isNotEmpty() }
                                        ?.toSet()
                                        .orEmpty(),
                                ),
                        )
                    }
        }

        /**
         * 设置流。
         *
         * **必须是 `get()` 而不是 `val settings = ...`**：`val` 会在构造时就把
         * [store] 绑死，之后 [useDataStoreForTest] 换掉 store，这个流仍然读旧实例 ——
         * 写入进了新 store、读却来自旧 store，表现为「写成功但读回是旧值」。
         * 惰性取值保证每次访问都绑定当前的 store。
         */
        val settings: Flow<Settings.AppSettings>
            get() = getSettingsFlow(store)

        /** 记录一次性数据迁移是否完成 */
        suspend fun updateMigrationDone(done: Boolean) {
            store.edit { preferences -> preferences[KEY_MIGRATION_DONE] = done }
        }

        /** 命名规范化迁移 v2 是否已完成（独立标志，见 KEY_PJM_NAMING_MIGRATION_V2） */
        suspend fun isPjmNamingMigrationDone(): Boolean = store.data.first()[KEY_PJM_NAMING_MIGRATION_V2] ?: false

        /** 记录命名规范化迁移 v2 是否完成 */
        suspend fun setPjmNamingMigrationDone(done: Boolean) {
            store.edit { preferences -> preferences[KEY_PJM_NAMING_MIGRATION_V2] = done }
        }

        suspend fun updateBooleanSetting(
            key: Preferences.Key<Boolean>,
            value: Boolean,
        ) {
            store.edit { preferences -> preferences[key] = value }
        }

        suspend fun updateIntSetting(
            key: Preferences.Key<Int>,
            value: Int,
        ) {
            store.edit { preferences -> preferences[key] = value }
        }

        suspend fun updateStringSetting(
            key: Preferences.Key<String>,
            value: String?,
        ) {
            store.edit { preferences ->
                if (value == null) {
                    preferences.remove(key)
                } else {
                    preferences[key] = value
                }
            }
        }

        suspend fun updateFloatSetting(
            key: Preferences.Key<Float>,
            value: Float,
        ) {
            store.edit { preferences -> preferences[key] = value }
        }

        suspend fun resetAllSettings() {
            // 两个迁移完成标志不能随「恢复出厂设置」被清掉，否则下次冷启动会重跑一次性迁移。
            // 先读出，清空后再写回。
            val namingDone = isPjmNamingMigrationDone()
            val migrationDone = store.data.first()[KEY_MIGRATION_DONE] ?: false
            // 第三个一次性迁移标志藏在 pjm_misc_prefs 里（文本分类迁移）。
            // 只保住 DataStore 的两个、却把这一个随 shared_prefs 一起清空，
            // 下次冷启动会重跑分类迁移，把用户手动调回「其他」的文件又挪进「文本」。
            val miscPrefs = context.getSharedPreferences("pjm_misc_prefs", Context.MODE_PRIVATE)
            val textsMigrated = miscPrefs.getBoolean("texts_category_migrated", false)
            store.edit { preferences ->
                preferences.clear()
                if (migrationDone) preferences[KEY_MIGRATION_DONE] = true
                if (namingDone) preferences[KEY_PJM_NAMING_MIGRATION_V2] = true
            }
            // 其余 SharedPreferences 不能只删 shared_prefs 下的 xml：实例在进程内缓存了内存态，
            // 删文件不会让已持有的实例重载，用户会一直读到旧值直到进程被杀。
            // 因此按文件名逐个 edit().clear().commit()，同时清掉内存与磁盘，也无需硬编码名单。
            runCatching {
                val spDir = java.io.File(context.applicationInfo.dataDir, "shared_prefs")
                spDir
                    .listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".xml") }
                    ?.forEach { file ->
                        val name = file.name.removeSuffix(".xml")
                        context
                            .getSharedPreferences(name, Context.MODE_PRIVATE)
                            .edit()
                            .clear()
                            .commit()
                    }
            }
            // 清完后写回一次性迁移标志：恢复出厂设置不应让历史迁移重跑。
            //
            // 这里**必须用 commit() 而不是 apply()**，lint 的 ApplySharedPref 警告在此处是误报：
            // apply() 是异步写盘，调用后立刻返回 —— 用户点完"重置"紧接着强杀进程，
            // 清空可能永远没落盘，下次启动还是旧设置；或者清空落了、这个迁移标志没落，
            // 历史迁移会在已被清空的库上重跑一次。
            // 重置是低频的破坏性操作，多等几毫秒换"确定生效"是对的。
            if (textsMigrated) {
                miscPrefs.edit().putBoolean("texts_category_migrated", true).commit()
            }
        }
    }
