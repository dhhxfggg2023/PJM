package com.dhhxfggg.pjm.domain.plugin

import android.content.Context
import androidx.core.content.edit
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.plugin.ipc.RemotePjmPlugin
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UiText
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 通用插件宿主管理器：导入、发现、加载、启停、卸载，并把插件注册进 [AiProviderRegistry]。
 *
 * ### 路由
 * 构造时把注册表的档案路由绑定到 [AiProviderStore.loadActive]，
 * 这样内置远端提供方与任意数量的插件提供方同时存在时，只按当前活动档案选。
 *
 * ### 故障隔离
 * 每个插件独立加载；一个包坏了只记在 [lastError] 里，不影响其它插件，也不影响内置服务。
 * 全部磁盘与反射操作都在 [Dispatchers.IO] 上，不阻塞启动与界面。
 */
@Singleton
class PjmPluginManager
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val registry: AiProviderRegistry,
        private val providerStore: AiProviderStore,
    ) {
        /** 默认在隔离 `:plugin` 进程装载 DEX；API 24/25 与单元测试回退主进程直载 */
        @Volatile
        internal var useRemoteProcess: Boolean =
            PluginIsolationPolicy.shouldUseIsolatedProcess(
                sdkInt = android.os.Build.VERSION.SDK_INT,
                robolectric = isRobolectricRuntime(),
            )

        private fun isRobolectricRuntime(): Boolean =
            android.os.Build.FINGERPRINT
                .orEmpty()
                .contains("robolectric")

        /** 界面/其它单例只通过公开面（导入、启停、状态、模型刷新）访问管理器；
         *  构造器与提供方内部类型保持 internal，不把实现细节暴露成公开 API。 */
        companion object {
            private const val TAG = "PjmPluginManager"
            private const val PREFS = "pjm_plugin_host"
        }

        private val appContext: Context = context.applicationContext
        private val installer = PjmPluginInstaller.inFilesDir(appContext.filesDir)
        private val secureStore = PjmPluginSecureStore(appContext)
        private val http = PluginHttpBridge()
        private val loader = PjmPluginLoader(installer, http, secureStore)
        private val prefs by lazy { appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
        private val providers = ConcurrentHashMap<String, PjmPluginProvider>()

        /** 每个已加载提供方对应的 [PjmPluginLoader.signatureOf] 指纹，用于识别同 id 同名的升级包。 */
        private val loadedSignatures = ConcurrentHashMap<String, String>()
        private val errors = ConcurrentHashMap<String, UiText>()
        private val lock = Any()

        init {
            registry.bindProfileRoute { providerStore.loadActive() }
        }

        /** 全部已安装插件（含停用的） */
        fun installed(): List<PjmPluginManifest> = installer.installed()

        /** 只读预览一个本地插件包（不安装、不写盘）；规则与 [PjmPluginInstaller.installFrom] 相同 */
        suspend fun preview(input: InputStream): PjmPluginInstaller.Preview =
            withContext(Dispatchers.IO) {
                synchronized(lock) { installer.preview(input) }
            }

        /** 插件是否启用（默认启用） */
        fun isEnabled(id: String): Boolean = prefs.getBoolean(enabledKey(id), true)

        /** 最近一次加载失败的原因；成功或未尝试时为 null */
        fun lastError(id: String): UiText? = errors[id]

        /** 已加载的插件提供方（未加载/停用/加载失败时为 null）；纯内存读取不阻塞主线程 */
        fun provider(id: String): PjmPluginProvider? = providers[id]

        /** 启动时调用：加载全部启用的插件并注册到提供方注册表 */
        suspend fun loadAll() =
            withContext(Dispatchers.IO) {
                synchronized(lock) { refreshLocked() }
            }

        /** 导入（或升级）一个插件包；成功后自动启用并尝试加载 */
        suspend fun install(input: InputStream): PjmPluginInstaller.Result =
            withContext(Dispatchers.IO) {
                synchronized(lock) {
                    val result = installer.installFrom(input)
                    if (result is PjmPluginInstaller.Result.Ok) {
                        prefs.edit { putBoolean(enabledKey(result.manifest.id), true) }
                        refreshLocked()
                    }
                    result
                }
            }

        /** 启用 / 停用一个插件（停用会注销它的提供方） */
        suspend fun setEnabled(
            id: String,
            enabled: Boolean,
        ) = withContext(Dispatchers.IO) {
            synchronized(lock) {
                prefs.edit { putBoolean(enabledKey(id), enabled) }
                refreshLocked()
            }
        }

        /** 卸载插件：注销提供方、清空私有存储、删目录。不会删除用户已有的模型档案。 */
        suspend fun uninstall(id: String) =
            withContext(Dispatchers.IO) {
                synchronized(lock) {
                    unregisterLocked(id)
                    secureStore.clear(id)
                    installer.uninstall(id)
                    prefs.edit { remove(enabledKey(id)) }
                    errors.remove(id)
                }
            }

        /**
         * 为插件确保一份模型档案：已有（presetId = plugin:<id>）则原样返回，否则新建。
         * 若当前没有生效档案，新档案会自动设为当前。
         */
        suspend fun ensureProfile(id: String): AiProviderProfile? {
            val manifest = installer.find(id) ?: return null
            val preset = AiProviderProfile.PLUGIN_PRESET_PREFIX + id
            val existing = providerStore.load().firstOrNull { it.presetId == preset }
            if (existing != null) {
                // 已存在但模型列表为空（上次拉取失败 / 旧版本遗留）：再替用户识别一次，
                // 否则插件档案光秃秃的一直是「不完整」，点进来也只能看到识别失败。
                if (existing.models.isEmpty() || existing.currentModelName.isBlank()) {
                    refreshModels(existing.id)
                    return providerStore.load().firstOrNull { it.id == existing.id } ?: existing
                }
                return existing
            }
            val profile =
                AiProviderProfile(
                    id = UUID.randomUUID().toString(),
                    name = manifest.name,
                    presetId = preset,
                    baseUrl = "",
                    models = emptyList(),
                    currentModelId = "",
                    enabled = true,
                )
            providerStore.add(profile)
            val activeId = providerStore.loadActiveId()
            val activeExists = activeId != null && providerStore.load().any { it.id == activeId }
            if (!activeExists) providerStore.setActive(profile.id)
            // 新建档案时立即拉一次模型列表：插件档案的模型全由插件提供，不预先识别就会是一个
            // 当前模型为空的「不完整」档案（setActive 会拒绝，聊天也选不到它）。
            // 之前只有删除后重建走到这里，表现为「删掉插件模型服务后再也用不了」。
            refreshModels(profile.id)
            return providerStore.load().firstOrNull { it.id == profile.id }
        }

        /**
         * 通过插件拉取模型目录并写回档案。
         *
         * 保留用户已选的思考档位；当前模型仍在列表里就不换，否则自动选第一个。
         * 拉取失败**保留旧列表**并返回失败原因（不把已有配置清空）。
         */
        suspend fun refreshModels(profileId: String): ModelRefresh {
            val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return ModelRefresh.Failed(AiFailureMessages.str(R.string.ai_err_plugin_profile_missing))
            val pluginId = profile.pluginId ?: return ModelRefresh.Failed(AiFailureMessages.str(R.string.ai_err_plugin_not_plugin_profile))
            val provider = providers[pluginId] ?: return ModelRefresh.Failed(errors[pluginId] ?: AiFailureMessages.str(R.string.ai_err_plugin_disabled_or_unloaded))
            val (fetched, error) = provider.fetchModels()
            if (fetched == null || fetched.isEmpty()) return ModelRefresh.Failed(error ?: AiFailureMessages.str(R.string.ai_err_plugin_no_models_returned))
            val latest = providerStore.load().firstOrNull { it.id == profileId } ?: return ModelRefresh.Failed(AiFailureMessages.str(R.string.ai_err_plugin_profile_missing))
            val existingById = latest.models.associateBy { it.id }
            val merged =
                fetched.map { discovered ->
                    val old = existingById[discovered.id]
                    discovered.copy(
                        reasoningEffort =
                            old?.reasoningEffort?.takeIf { it in discovered.supportedEfforts }
                                ?: old?.reasoningEffort?.takeIf { discovered.supportedEfforts.isEmpty() },
                    )
                }
            val keep = latest.currentModelId.takeIf { id -> fetched.any { it.id == id } }
            val chosen = keep ?: fetched.first().id
            providerStore.update(latest.copy(models = merged, currentModelId = chosen))
            return ModelRefresh.Success(merged.size)
        }

        /**
         * 通过插件做一次最小连通性自检。
         *
         * [TestOutcome.detail] 是可延迟本地化的 [UiText]：宿主自己产生的原因（档案不存在、
         * 未选模型等）走字符串资源；插件返回的回话或错误原文原样透传。
         */
        suspend fun testConnection(profileId: String): TestOutcome {
            val profile =
                providerStore.load().firstOrNull { it.id == profileId }
                    ?: return TestOutcome(false, AiFailureMessages.str(R.string.ai_err_plugin_profile_missing))
            val pluginId = profile.pluginId ?: return TestOutcome(false, AiFailureMessages.str(R.string.ai_err_plugin_not_plugin_profile))
            val provider =
                providers[pluginId]
                    ?: return TestOutcome(false, errors[pluginId] ?: AiFailureMessages.str(R.string.ai_err_plugin_disabled_or_unloaded))
            val model = profile.currentModelName.ifBlank { return TestOutcome(false, AiFailureMessages.str(R.string.ai_err_plugin_no_model_selected)) }
            val (ok, detail) = provider.test(model, profile.currentModel?.reasoningEffort?.wire)
            // 插件返回的回话（成功）或错误原文（失败）都由 provider 包成 DynamicString；为空时给宿主兜底。
            return TestOutcome(ok, detail ?: AiFailureMessages.str(R.string.ai_err_plugin_test_empty_reply))
        }

        /** 重新扫描磁盘并加载（例如用户在外部替换了包） */
        suspend fun reload() = loadAll()

        private fun refreshLocked() {
            val manifests = installer.installed()
            val wanted = manifests.filter { isEnabled(it.id) }.map { it.id }.toSet()
            // 先注销已删除或已停用的
            (providers.keys - wanted).forEach { unregisterLocked(it) }
            manifests.forEach { manifest ->
                if (manifest.id !in wanted) {
                    errors.remove(manifest.id)
                    return@forEach
                }
                val current = providers[manifest.id]
                val signature = loader.signatureOf(manifest)
                // 必须比对加载指纹（清单 + DEX 大小/mtime），不能只看显示名：
                // 同名升级包若被当成没变化，新 DEX 与收窄后的 allowHosts 永远不会生效。
                if (current != null && !current.isCircuitOpen && loadedSignatures[manifest.id] == signature) return@forEach
                unregisterLocked(manifest.id)
                loadOneLocked(manifest)
            }
        }

        private fun loadOneLocked(manifest: PjmPluginManifest): PjmPluginProvider? {
            val signature = loader.signatureOf(manifest)
            if (!useRemoteProcess) {
                when (val loaded = loader.load(manifest)) {
                    is PjmPluginLoader.Loaded.Ok -> {
                        val provider =
                            PjmPluginProvider(
                                pluginId = manifest.id,
                                displayName = manifest.name,
                                instance = loaded.instance,
                                host = loaded.host,
                            ) { providerStore.loadActive() }
                        providers[manifest.id] = provider
                        loadedSignatures[manifest.id] = signature
                        errors.remove(manifest.id)
                        registry.register(provider)
                        return provider
                    }
                    is PjmPluginLoader.Loaded.Failed -> {
                        errors[manifest.id] = loaded.reason
                        PjmLogger.w(TAG, "插件 ${manifest.id} 加载失败")
                        return null
                    }
                }
            }
            // 生产默认路径：在独立 :plugin 进程装载 DEX，主进程只持 Binder 代理。
            val host = PjmPluginHost(manifest, http, secureStore)
            val remote = RemotePjmPlugin(appContext, manifest, host)
            val failure = kotlinx.coroutines.runBlocking { remote.preload() }
            if (failure != null) {
                errors[manifest.id] = failure
                remote.close()
                PjmLogger.w(TAG, "插件远端加载失败 ${manifest.id}")
                return null
            }
            val provider =
                PjmPluginProvider(
                    pluginId = manifest.id,
                    displayName = manifest.name,
                    instance = remote,
                    host = host,
                    onTimeoutTripped = { runCatching { remote.killRemoteProcess() } },
                ) { providerStore.loadActive() }
            providers[manifest.id] = provider
            loadedSignatures[manifest.id] = signature
            errors.remove(manifest.id)
            registry.register(provider)
            return provider
        }

        private fun unregisterLocked(id: String) {
            loadedSignatures.remove(id)
            val old = providers.remove(id) ?: return
            runCatching { registry.unregister(old) }
            old.closeQuietly()
        }

        private fun enabledKey(id: String): String = "enabled.$id"
    }

/** 模型目录刷新结果 */
sealed interface ModelRefresh {
    data class Success(
        val count: Int,
    ) : ModelRefresh

    data class Failed(
        val reason: UiText,
    ) : ModelRefresh
}

/** 连通性自检结果 */
data class TestOutcome(
    val ok: Boolean,
    val detail: UiText,
)
