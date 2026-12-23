package com.dhhxfggg.pjm

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiBalanceQuery
import com.dhhxfggg.pjm.domain.ai.AiModelCatalog
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiProviderPresets
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AiProviderTester
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManager
import com.dhhxfggg.pjm.ui.viewmodel.AiProvidersViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 模型服务页状态流转（O9）。
 *
 * 这一层原先没有直接用例：纯逻辑（编码/解码、模型分类）都有测试，
 * 但「点一下之后状态怎么变、DataStore 里落了什么」完全没人守。
 * 出问题时的表现是「改了没生效」「删了档案后当前指针悬空」这类静默错误。
 *
 * ### Robolectric 下的并发纪律
 * 主 Looper 默认 PAUSED：ViewModel 的 `viewModelScope` 续体要靠 `idle()` 才会跑。
 * 因此**绝不能在测试线程（就是主线程）上 runBlocking 做 DataStore 读写** ——
 * 那会一边阻塞主线程、一边等一个需要主线程推进的协程，直接死锁。
 * 所有落盘操作都丢到后台线程，主线程只负责 `idle()` 与轮询。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AiProvidersViewModelTest {
    private lateinit var app: Application
    private lateinit var store: AiProviderStore
    private lateinit var io: java.util.concurrent.ExecutorService

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        store = AiProviderStore(app)
        io = Executors.newCachedThreadPool()
        awaitOnIo {
            store.saveAll(emptyList())
            store.setActiveId(null)
        }
    }

    @After
    fun tearDown() {
        awaitOnIo {
            store.saveAll(emptyList())
            store.setActiveId(null)
        }
        io.shutdownNow()
    }

    /** 让主 Looper 队列里已排队的任务跑完（Robolectric 默认 PAUSED） */
    private fun flush() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    /**
     * 在后台线程执行一段挂起代码，主线程只 idle + 轮询等待。
     *
     * 直接 runBlocking 会死锁（见类注释）；这里既不阻塞主线程的可见性，
     * 又能让 viewModelScope 的续体在轮询中被推进。
     */
    private fun <T> awaitOnIo(
        timeoutMs: Long = 20_000,
        block: suspend () -> T,
    ): T {
        val future = io.submit(Callable { runBlocking { block() } })
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!future.isDone && System.currentTimeMillis() < deadline) {
            flush()
            Thread.sleep(10)
        }
        return future.get(5, TimeUnit.SECONDS)
    }

    private fun waitUntil(
        timeoutMs: Long = 10_000,
        predicate: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            flush()
            if (predicate()) return true
            Thread.sleep(10)
        }
        flush()
        return predicate()
    }

    private fun viewModel(): AiProvidersViewModel {
        val registry = AiProviderRegistry()
        return AiProvidersViewModel(
            context = app,
            providerStore = store,
            modelCatalog = AiModelCatalog(),
            tester = AiProviderTester(),
            balanceQuery = AiBalanceQuery(),
            pluginManager = PjmPluginManager(app, registry, store),
        )
    }

    /** 直接写一份档案（跳过界面流程，只准备状态） */
    private fun seed(
        id: String,
        models: List<String> = listOf("m1"),
        currentModelId: String = models.first(),
    ): String {
        val preset = AiProviderPresets.all.first()
        awaitOnIo {
            store.add(
                preset.toProfile(id).copy(
                    models = models.map { AiModelEntry(id = it) },
                    currentModelId = currentModelId,
                ),
            )
        }
        return id
    }

    private fun profiles() = awaitOnIo { store.load() }

    @Test
    fun firstProfileFromPresetBecomesActiveAndIsReportedToCaller() {
        // 选一个需要 Key 的预设：需要的 Key 为空时不会自动拉 /models，测试不打网络
        val preset = AiProviderPresets.all.first { it.requiresApiKey }
        val vm = viewModel()
        var createdId: String? = null
        vm.addFromPreset(preset) { createdId = it }

        assertTrue("新建的档案要回写到 state", waitUntil { vm.state.value.profiles.size == 1 })
        val profile =
            vm.state.value.profiles
                .single()
        assertEquals("回调必须给出新档案 id", profile.id, createdId)
        assertEquals("第一份档案应自动设为当前", profile.id, vm.state.value.activeId)
        assertEquals("档案来自所选预设", preset.id, profile.presetId)
        assertTrue("读完要置 loaded，界面才不会一直转圈", vm.state.value.loaded)
    }

    @Test
    fun addManualModelTrimsNameAndDoesNotDuplicateExistingEntry() {
        val id = seed("p-manual")
        val vm = viewModel()

        vm.addManualModel(id, "  my-model  ")
        assertTrue(
            "手填模型要成为当前模型",
            waitUntil {
                vm.state.value.profiles
                    .singleOrNull()
                    ?.currentModelId == "my-model"
            },
        )
        assertEquals("名字要去掉首尾空白，且新条目追加在末尾", listOf("m1", "my-model"), profiles().single().models.map { it.id })

        // 再填同一个名字：只切换、不重复追加（识别成功后再手填同名很常见）
        vm.addManualModel(id, "my-model")
        flush()
        assertEquals("同名条目不得重复追加", 2, profiles().single().models.size)
    }

    @Test
    fun blankManualModelNameIsIgnored() {
        val id = seed("p-blank")
        val vm = viewModel()
        vm.addManualModel(id, "   ")
        flush()
        val profile = profiles().single()
        assertEquals("空白模型名必须被忽略", listOf("m1"), profile.models.map { it.id })
        assertEquals("当前模型不能被空白名覆盖", "m1", profile.currentModelId)
    }

    @Test
    fun reasoningEffortIsStoredOnTheMatchingModelOnly() {
        val id = seed("p-effort", models = listOf("a", "b"), currentModelId = "a")
        val vm = viewModel()

        vm.setReasoningEffort(id, "b", AiReasoningEffort.HIGH)
        assertTrue(
            "思考强度要写到对应模型条目上",
            waitUntil {
                profiles()
                    .single()
                    .models
                    .first { it.id == "b" }
                    .reasoningEffort == AiReasoningEffort.HIGH
            },
        )
        assertNull(
            "不能顺带改到别的模型",
            profiles()
                .single()
                .models
                .first { it.id == "a" }
                .reasoningEffort,
        )
    }

    @Test
    fun disablingProfileKeepsItListedButItIsNoLongerActive() {
        val id = seed("p-disable")
        awaitOnIo { store.setActive(id) }
        val vm = viewModel()

        vm.setEnabled(id, false)
        assertTrue("停用要落库", waitUntil { profiles().single().enabled.not() })
        assertNull("停用的档案不能继续充当当前生效档案", awaitOnIo { store.loadActive() })
        assertTrue(
            "但档案本身仍在列表里（用户可再启用）",
            vm.state.value.profiles
                .any { it.id == id },
        )
    }

    @Test
    fun deletingProfileClearsActivePointerAndConfigurationFlag() {
        val id = seed("p-delete")
        awaitOnIo { store.setActive(id) }
        val vm = viewModel()

        vm.delete(id)
        assertTrue(
            "删档要从 state 里消失",
            waitUntil {
                vm.state.value.profiles
                    .isEmpty()
            },
        )
        assertNull("指向已删档案的当前指针必须一起清掉", awaitOnIo { store.loadActiveId() })
        assertFalse("没有档案时不能声称已配置", awaitOnIo { store.isConfigured() })
    }

    @Test
    fun clearTestResultOnlyClearsTheResultNotTheProfiles() {
        seed("p-test-result")
        val vm = viewModel()
        assertTrue(
            waitUntil {
                vm.state.value.profiles
                    .isNotEmpty()
            },
        )

        vm.clearTestResult()
        flush()
        assertNull("清结果只清结果字段", vm.state.value.testResult)
        assertNotNull(
            "档案不能被顺手清掉",
            vm.state.value.profiles
                .singleOrNull(),
        )
    }
}
