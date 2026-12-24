package com.dhhxfggg.pjm

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import coil3.video.VideoFrameDecoder
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.ViewHistoryDao
import com.dhhxfggg.pjm.debug.DebugChatSimEntry
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiStartupGate
import com.dhhxfggg.pjm.domain.ai.ChatAttachmentStore
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.RemoteAiProvider
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.CapabilityBootstrap
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManager
import com.dhhxfggg.pjm.domain.service.TakeoverStarter
import com.dhhxfggg.pjm.domain.shizuku.ShizukuBridge
import com.dhhxfggg.pjm.domain.util.AppBackgroundScope
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.DiscoveryPlayerPool
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.FingerprintBackfill
import com.dhhxfggg.pjm.domain.util.FrameMonitor
import com.dhhxfggg.pjm.domain.util.IntegritySweeper
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.SettingsManager
import com.dhhxfggg.pjm.domain.util.ThumbnailSyncManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath

/**
 */
@HiltAndroidApp
class MainApplication :
    Application(),
    SingletonImageLoader.Factory {
    companion object {
        /**
         *
         * 未捕获的异常会沿作用域冒泡到线程的默认处理器，直接让整个应用崩溃。
         * 后台补齐缩略图、命名迁移、后台删除等都在这个作用域里跑，
         * 任何一处漏掉的异常都会变成用户看到的闪退。
         */
        val applicationScope: CoroutineScope get() = AppBackgroundScope.scope

        /** 是否开启 7z 兼容层支持 */
        const val IS_SEVEN_ZIP_ENABLED: Boolean = true

        /**
         * 清空 Coil 的图片内存缓存。
         *
         * Coil 3 不提供「后台时把内存缓存降到 0%」的构建期开关
         * （3.5.0 的 [coil3.ImageLoader.Builder] 上没有这个方法），
         * 所以在内存压力回调里直接清 —— 效果等价，且不用等 Coil 升版本。
         *
         * 为什么必须自己清：Coil 的默认策略是**后台不驱逐**任何内存缓存条目，
         * 而本应用带一个 mediaPlayback 前台服务（音频播放）——
         * 有前台服务时进程停在 IMPORTANCE_FOREGROUND_SERVICE，
         * 系统根本不会发 TRIM_MEMORY_UI_HIDDEN，
         * 于是图片内存缓存（可用堆的 25%）在整个播放期间都留着不释放。
         *
         * 磁盘缓存不动：它是持久化的，重建要读盘，内存压力下重建比留着更糟。
         *
         * @param app 应用实例（取 Coil 单例要一个 Context）
         */
        fun clearImageMemoryCache(app: Application) {
            runCatching {
                SingletonImageLoader.get(app).memoryCache?.clear()
            }
        }
    }

    /**
     * 非组件（Application）获取 Hilt 单例的入口。
     * 用于在冷启动阶段拉起缩略图后台同步。
     */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface MainAppEntryPoint {
        fun thumbnailSyncManager(): ThumbnailSyncManager

        fun fileDao(): FileDao

        fun viewHistoryDao(): ViewHistoryDao

        fun settingsManager(): SettingsManager

        fun aiProviderRegistry(): AiProviderRegistry

        fun remoteAiProvider(): RemoteAiProvider

        /** 通用插件宿主：启动时发现并加载本机插件，把模型服务注册进提供方注册表 */
        fun pjmPluginManager(): PjmPluginManager

        fun capabilityBootstrap(): CapabilityBootstrap

        fun aiToolRegistry(): AiToolRegistry

        /** 聊天记录（调试版的模拟对话直接往里写） */
        fun chatDao(): ChatDao

        /** 聊天附件的字节存储（模拟对话要造一张真实的图） */
        fun chatAttachmentStore(): ChatAttachmentStore

        /**
         * 聊天编排。
         *
         * 设备测试要走**真实链路**（模型提议 → 闸门裁决 → 待批状态 → 用户应答 →
         * 工具执行），这条链路的所有者只在 ChatService 里；替身把它拆开后，
         * 被验证的就只剩「替身 + 工具」，而中间那三种状态本来就是分开的类。
         */
        fun chatService(): ChatService

        /** 授权策略（三档读/改/删/联网），设备测试要先把 SYSTEM 档打开 */
        fun agentPolicyStore(): AgentPolicyStore

        /** 逐个能力的停用名单：上一个用例崩掉可能留下残留，跑前要清 */
        fun toolPreferencesStore(): ToolPreferencesStore
    }

    /**
     * 创建 Coil 3 的全局 ImageLoader 单例。
     * 配置了内存缓存、磁盘缓存、视频帧解码支持，并禁用了交叉淡入以优化瞬间展示体验。
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader
            .Builder(context)
            .memoryCache {
                MemoryCache
                    .Builder()
                    .maxSizePercent(context, 0.25) // 占用可用内存的 25%
                    .build()
            }.diskCache {
                DiskCache
                    .Builder()
                    .directory(
                        context.filesDir
                            .resolve("pjm_thumbnail_cache")
                            .absolutePath
                            .toPath(),
                    ).maxSizeBytes(512 * 1024 * 1024) // 512MB 磁盘缓存
                    .build()
            }.components {
                // 添加视频缩略图支持
                add(VideoFrameDecoder.Factory())
                // SVG 解码：IMAGE_EXT 里一直声明支持 svg，但没有这个解码器时
                // SVG 会显示成空白 —— 「声明支持却打不开」比不声明更糟。
                add(SvgDecoder.Factory())
                // 动图解码：GIF 与动图 WebP 不是 Coil 的默认解码器，
                // 缺了它们时 GIF 只显示第一帧 —— 同样是「声明支持却打不开」。
                //
                // AnimatedImageDecoder 走系统的 ImageDecoder，**API 28+**；
                // 更低的版本用 GifDecoder（纯 Kotlin 实现，任何版本都能用）。
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(AnimatedImageDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }.allowHardware(enable = true)
            .crossfade(enable = false)
            .build()

    private val shizukuInitialized =
        java.util.concurrent.atomic
            .AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        // 显式初始化日志引擎，确保文件物理落盘
        PjmLogger.init(this)
        // 音效设置迁移/读取移到 IO 线程，避免冷启动主线程做 SharedPreferences 迁移 commit() 与 Equalizer IPC；
        // 播放器创建时由 AudioSettings.ensureReady() 保证已就绪。
        if (!Build.FINGERPRINT.contains("robolectric")) {
            applicationScope.launch(Dispatchers.IO) { runCatching { AudioSettings.init(this@MainApplication) } }
        }
        // 单元测试（Robolectric）不跑冷启动维护任务：它们会对真实磁盘/偏好文件做读写，
        // 与同一 JVM 里并发的用例互相干扰（例如完整性抽查用真实时间写 last_run_at，
        // 会让「24 小时门控」这类用例变得不确定）。生产构建永远不满足该条件。
        val isUnitTest = Build.FINGERPRINT.contains("robolectric")
        // 调试版慢帧统计（release 自动禁用），用于定位具体页面的掉帧。
        //
        // 单元测试里**不能**启动：FrameMonitor 是进程级单例，它的 Choreographer 回调
        // 每帧都会重新 post 一次自己 —— 在 Robolectric 里这会让主 Looper 永远不 idle，
        // Compose UI 测试的 waitForIdle() 就此永远等下去（整个测试进程挂死）。
        if (!isUnitTest) {
            FrameMonitor.start(this)
        }
        // FrameMonitor 的 Choreographer 回调此前从不 stop —— 进程活着就每帧回调，
        // 全项目没有一处 stop() 调用。现在由 Activity 生命周期驱动：全部 Activity 都 onStop 时
        // stop()，任一 onStart 时 start()（start 本身幂等，不会重复注册回调）。
        registerActivityLifecycleCallbacks(PjmActivityCallbacks())
        // 发现页 ExoPlayer 池从不响应系统内存压力。onTrimMemory 时回收：
        // 空闲实例 release、在用实例只 stop（见 DiscoveryPlayerPool.trimMemory）。
        registerComponentCallbacks(PjmMemoryCallbacks(this))

        // 安装全局崩溃捕获：未捕获异常写入 error 日志，便于事后定位
        PjmLogger.installCrashHandler()

        // 初始化 Shizuku 桥接（检测服务/授权状态，用于突破 Android/data 访问限制）。
        //
        // 它会查一次 PackageManager（getPackageInfo）并注册几个监听器 —— 都是同步 IO，
        // 放在 onCreate 里会直接占用首帧。挪到后台：授权状态是 StateFlow，界面晚几毫秒
        // 拿到「未就绪」不影响任何交互；而 binder 监听是 sticky 的，不会漏事件。
        applicationScope.launch(Dispatchers.Default) {
            if (!shizukuInitialized.compareAndSet(false, true)) return@launch
            runCatching { ShizukuBridge.init(this@MainApplication) }
                .onFailure { e -> PjmLogger.w("MainApplication", "Shizuku 初始化失败: ${e.message}") }
        }

        // AI provider 与能力包装配原本在 onCreate 主线程同步跑：EntryPointAccessors
        // 会实例化整段 Hilt 图（Room / DataStore / 工具包），是首帧前最大的同步块之一。
        // 现在挪到后台，并用 AiStartupGate 保证「聊天开始前注册表已装配」：
        // ChatService / AiProviderRegistry 会 awaitReady()，而不是让用户发出空工具请求。
        AiStartupGate.arm()
        applicationScope.launch(Dispatchers.Default) {
            try {
                val entry = EntryPointAccessors.fromApplication(this@MainApplication, MainAppEntryPoint::class.java)
                // 注册远端 AI 提供方：注册表是运行期选提供方的唯一入口，
                // 界面（走 AiEngine）与聊天编排（走注册表）看到的是同一份判断。
                entry.aiProviderRegistry().register(entry.remoteAiProvider())
                // 通用插件宿主：发现并加载本机插件（没有插件时是空操作）；
                // 单个插件坏了只记录在该插件名下，不影响内置服务与其它插件。
                runCatching { entry.pjmPluginManager().loadAll() }
                    .onFailure { e -> PjmLogger.w("MainApplication", "插件加载失败（不影响内置服务）: ${e.message}", e) }
                // 能力包必须早于任何一次对话：聊天装配请求时会枚举能力清单。
                val failed = entry.capabilityBootstrap().install()
                if (failed.isNotEmpty()) {
                    AppNoticeBus.warning(
                        title = getString(R.string.toast_capability_partial),
                        detail = failed.joinToString("、"),
                    )
                }
            } catch (e: Throwable) {
                // 注册失败不影响 App 其余功能 —— AI 只是可选能力。
                PjmLogger.w("MainApplication", "AI 启动装配失败（AI 功能不可用）: ${e.message}", e)
            } finally {
                // 即使失败也放行：聊天应报「AI 不可用」，而不是永远等闸门。
                AiStartupGate.markReady()
            }
        }

        // 调试版：首次启动写入一段覆盖全部消息形态的模拟对话（release 变体是空实现）。
        // 放在能力包装配之后：它要往数据库写附件行，而那些行引用的库内文件
        // 只有在「填充过示例数据」时才存在 —— 不存在时模拟器自己会跳过那几条。
        if (!isUnitTest) {
            // 调试版模拟对话要写数据库（几十条消息 + 附件行），必须离开主线程。
            // 它是演示脚手架：晚几毫秒写入不影响任何真实功能。
            applicationScope.launch(Dispatchers.IO) {
                runCatching { DebugChatSimEntry.seedIfNeeded(this@MainApplication) }
                    .onFailure { e -> PjmLogger.w("MainApplication", "模拟对话写入失败: ${e.message}") }
            }
        }

        // 冷启动后自动补齐缺失缩略图（半永久缓存，空闲时后台生成，不抢进度条）。
        // EntryPointAccessors 会实例化 Hilt 图，挪到后台；scheduleSync 自己会再延迟。
        applicationScope.launch(Dispatchers.Default) {
            if (Build.FINGERPRINT.contains("robolectric")) return@launch
            delay(12_000L)
            while (CabinetManager.isOperationActive) delay(2000L)
            runCatching {
                EntryPointAccessors
                    .fromApplication(this@MainApplication, MainAppEntryPoint::class.java)
                    .thumbnailSyncManager()
                    .scheduleSync(initialDelayMs = 1000)
            }.onFailure { e -> PjmLogger.w("MainApplication", "ThumbnailSyncManager 初始化失败: ${e.message}") }
        }

        PjmLogger.i("MainApplication", "PJM 应用引擎已启动，兼容层支持: $IS_SEVEN_ZIP_ENABLED")

        // 冷启动错峰（核心修复）：原来 6 个后台任务在 onCreate 里同时起跑，磁盘 IO 互相争抢，
        // 首屏那几秒的卡顿主要来自这里。现在按「轻→重」用 delay 拉开（都在后台协程里，
        // 不阻塞主线程），总跨度约 10 秒；最重的完整性抽查排在最后。
        //
        // 冷启动后清理浏览历史中已不存在文件的孤儿记录（避免历史表膨胀）
        applicationScope.launch(CabinetManager.PjmDispatchers.Database) {
            if (isUnitTest) return@launch
            delay(800)
            runCatching {
                EntryPointAccessors
                    .fromApplication(this@MainApplication, MainAppEntryPoint::class.java)
                    .viewHistoryDao()
                    .purgeOrphans()
            }.onFailure { e -> PjmLogger.w("MainApplication", "浏览历史清理跳过: ${e.message}") }
        }

        // 冷启动清理：进程被强杀时残留的容器临时文件（`*.tmp_*`）。
        // 放在命名迁移之前 —— 否则迁移扫描会先看到这些半成品。
        applicationScope.launch(CabinetManager.PjmDispatchers.IO) {
            if (isUnitTest) return@launch
            delay(2000)
            runCatching { CabinetManager.cleanupStaleTempFiles(this@MainApplication) }
                .onFailure { e -> PjmLogger.w("MainApplication", "容器临时文件清理跳过: ${e.message}") }
        }

        // 每日完整性抽查：几十 GB 长期放在闪存上，静默损坏是真实存在的。
        // 每 24 小时抽查一批（500 个）文件的哈希，轮流推进、后台静默，
        // **只读 + 只报告，绝不改动任何文件**（详见 IntegritySweeper）。
        // 只有发现问题时才提示，且提示只说明数量与去处，不弹窗打断。
        applicationScope.launch(CabinetManager.PjmDispatchers.IO) {
            if (isUnitTest) return@launch
            delay(8000)
            runCatching {
                val entry = EntryPointAccessors.fromApplication(this@MainApplication, MainAppEntryPoint::class.java)
                val report = IntegritySweeper.sweepIfDue(this@MainApplication, entry.fileDao())
                if (report != null && (report.missing > 0 || report.corrupted > 0)) {
                    val n = report.missing + report.corrupted
                    AppNoticeBus.warning(
                        title = getString(R.string.toast_integrity_sweep_found, n),
                    )
                }
            }.onFailure { e -> PjmLogger.w("MainApplication", "完整性抽查跳过: ${e.message}") }
        }

        // 一次性分类迁移：把「其他」里能当文本读的（txt/md/日志/代码）挪到新的「文本」分类。
        // 只改数据库标签，不动磁盘文件 —— FileEntity.relativePath 才是定位依据。
        applicationScope.launch(CabinetManager.PjmDispatchers.Database) {
            if (isUnitTest) return@launch
            delay(3200)
            runCatching {
                val prefs = getSharedPreferences("pjm_misc_prefs", MODE_PRIVATE)
                if (prefs.getBoolean("texts_category_migrated", false)) return@launch
                val entry = EntryPointAccessors.fromApplication(this@MainApplication, MainAppEntryPoint::class.java)
                val dao = entry.fileDao()
                // 必须连磁盘一起搬：全量同步按目录重建索引、category 完全由所在目录决定。
                // 只改数据库标签时，用户一旦点「重建索引」，被迁移的文件会静默回到「其他」，
                // 而迁移标志已置位、不会再跑第二次 —— 迁移等于永久失效。
                val moved =
                    CabinetManager.migrateCategoryOnDisk(
                        context = this@MainApplication,
                        fileDao = dao,
                        fromCategory = CabinetManager.CAT_OTHERS,
                        toCategory = CabinetManager.CAT_TEXTS,
                        shouldMove = { name -> FileUtils.isTextFile(name) },
                    )
                // 只有真正搬完才置位标志：抛异常时走 onFailure，下次启动继续重试剩余文件
                prefs.edit().putBoolean("texts_category_migrated", true).apply()
                if (moved > 0) PjmLogger.i("MainApplication", "文本分类迁移完成: " + moved + " 个文件")
            }.onFailure { e -> PjmLogger.w("MainApplication", "文本分类迁移跳过: " + e.message) }
        }

        // 一次性命名迁移：把旧命名规则的加密容器统一为最新规范
        // `前缀_yyyyMMdd_HHmmss.pjm.N`（旧规则形如 Export_<毫秒>.pjm.1、X.pjm 单卷缺数字）
        // 使用版本化标志（v2），保证在旧迁移已置位的情况下本次也会执行一次；
        // 迁移幂等、失败不写标志，下次启动自动重试，且不会阻塞启动。
        applicationScope.launch(CabinetManager.PjmDispatchers.Database) {
            if (isUnitTest) return@launch
            delay(4800)
            runCatching {
                val entry = EntryPointAccessors.fromApplication(this@MainApplication, MainAppEntryPoint::class.java)
                val settingsManager = entry.settingsManager()
                if (!settingsManager.isPjmNamingMigrationDone()) {
                    val migratedCount = CabinetManager.migrateLegacyPjmNaming(this@MainApplication, entry.fileDao())
                    if (migratedCount > 0) {
                        PjmLogger.i("MainApplication", "PJM 命名迁移完成：$migratedCount 个旧命名文件已统一")
                    }
                    settingsManager.setPjmNamingMigrationDone(true)
                }
            }.onFailure { e -> PjmLogger.w("MainApplication", "PJM 命名迁移跳过: ${e.message}") }
        }

        // 后台增量补齐内容指纹：完整性校验只对「有 MD5」的文件下结论，
        // 没有指纹的条目一律报「未参与校验」，缺指纹的计数只增不减 ——
        // 用户得定期手动点「补建指纹」来维护索引，这不是一个正常 App 该有的行为。
        // 入库路径已经顺手算好 MD5（见 CabinetManager.digestFileToEntity），
        // 这里兜住历史数据与算失败的部分：空闲时慢速推进、断点续跑、只写一列、不删文件。
        applicationScope.launch(CabinetManager.PjmDispatchers.IO) {
            if (isUnitTest) return@launch
            delay(15_000L)
            while (CabinetManager.isOperationActive) delay(2000L)
            runCatching {
                val entry = EntryPointAccessors.fromApplication(this@MainApplication, MainAppEntryPoint::class.java)
                FingerprintBackfill.start(this@MainApplication, entry.fileDao())
            }.onFailure { e -> PjmLogger.w("MainApplication", "指纹补齐跳过: ${e.message}") }
        }

        // 一次性清理：应用内数据库备份功能已移除（用户确认不再需要备份），
        // 删掉历史遗留的 pjm_db_backup_*.db（每个都是整库副本，占空间且永不更新），
        // 顺手清掉只为该功能存在的 pjm_backup_prefs。目录空了连目录一起删。
        applicationScope.launch(CabinetManager.PjmDispatchers.IO) {
            if (isUnitTest) return@launch
            delay(10000)
            runCatching {
                val backupDir = java.io.File(filesDir, "backups")
                val stale =
                    backupDir
                        .listFiles()
                        ?.filter { it.isFile && it.name.startsWith("pjm_db_backup_") }
                        .orEmpty()
                val reclaimed = stale.sumOf { it.length() }
                stale.forEach { it.delete() }
                if (backupDir.exists() && backupDir.listFiles()?.isEmpty() == true) backupDir.delete()
                java.io.File(filesDir.parentFile, "shared_prefs/pjm_backup_prefs.xml").delete()
                if (stale.isNotEmpty()) {
                    PjmLogger.i("MainApplication", "已清理历史数据库备份：${stale.size} 个文件，释放 ${reclaimed / 1024 / 1024} MB")
                }
            }.onFailure { e -> PjmLogger.w("MainApplication", "历史备份清理跳过: ${e.message}") }
        }

        // 「应用接管」：被接管列表非空时确保观察者服务在跑。
        // 冷启动兜底（服务被系统回收/用户强杀后重新拉起）；开机广播会先于这里触发一次。
        TakeoverStarter.startIfEnabled(this)
    }

    /**
     * Activity 可见性驱动的慢帧统计开关。
     *
     * 用计数而不是布尔：Activity 切换时 onStart(B) 可能先于 onStop(A)，
     * 只在「从 0 变 1」与「从 1 变 0」时切换，避免中途 stop 掉仍在使用的监控。
     * 回调都跑在主线程，普通 Int 即可（无需原子类）。
     */
    private class PjmActivityCallbacks : Application.ActivityLifecycleCallbacks {
        private var startedCount = 0

        override fun onActivityStarted(activity: Activity) {
            // 单元测试里同样不启动（理由见 onCreate 里的说明）：
            // FrameMonitor 的回调链会让 Robolectric 的主 Looper 永远不 idle。
            if (Build.FINGERPRINT.contains("robolectric")) return
            if (startedCount++ == 0) FrameMonitor.start(activity)
        }

        override fun onActivityStopped(activity: Activity) {
            if (startedCount > 0 && --startedCount == 0) FrameMonitor.stop()
        }

        override fun onActivityCreated(
            activity: Activity,
            savedInstanceState: Bundle?,
        ) = Unit

        override fun onActivityResumed(activity: Activity) = Unit

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(
            activity: Activity,
            outState: Bundle,
        ) = Unit

        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    /**
     * 系统内存压力回调：回收发现页 ExoPlayer 与 Coil 内存缓存。
     *
     * 只在应用不可见（UI_HIDDEN 及更严重）时回收：trimMemory() 会 stop 正在使用的实例，
     * 前台可见时调用会直接打断用户正在看的视频。
     *
     * 持有 Application 引用是为了清 Coil 内存缓存（取单例需要一个 Context）。
     * Application 的生命周期与进程一致，不构成泄漏。
     */
    private class PjmMemoryCallbacks(
        private val app: Application,
    ) : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                DiscoveryPlayerPool.trimMemory()
                clearImageMemoryCache(app)
            }
        }

        override fun onLowMemory() {
            // onLowMemory 在前台也会回调，而 trimMemory() 会 stop 正在播放的实例。
            // 前台可见时调用等于「看视频看到一半被系统内存回调打断」，
            // 因此这里只回收空闲池，不动在用实例。
            DiscoveryPlayerPool.releaseIdle()
            clearImageMemoryCache(app)
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit
    }
}
