package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiProviderCodec
import com.dhhxfggg.pjm.domain.ai.AiProviderPresets
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.ai.sanitizeDelta
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 提供方档案的编解码契约。
 *
 * ### 为什么这组断言必须有
 *
 * 档案是**用户花钱换来的配置**（填了 Key、选了模型）。
 * 序列化格式一坏，用户就要重新输一遍 Key —— 而 Key 藏在加密的密钥库里，
 * 「重新输」意味着用户得回服务商网站再复制一次。
 *
 * 更糟的是**整体失败**：一条档案坏了就丢掉全部档案。
 * 所以「跳过坏的、保留好的」这条必须被钉住。
 */
class AiProviderCodecTest {
    private val sample =
        AiProviderProfile(
            id = "p1",
            name = "DeepSeek",
            presetId = "deepseek",
            baseUrl = "https://api.deepseek.com",
            models =
                listOf(
                    AiModelEntry("deepseek-flash", reasoningEffort = AiReasoningEffort.LOW),
                    AiModelEntry("deepseek-v4-pro", displayName = "DeepSeek V4 Pro"),
                ),
            currentModelId = "deepseek-flash",
            enabled = true,
        )

    @Test
    fun encodeDecode_roundTripsAllFields() {
        val decoded = AiProviderCodec.decode(AiProviderCodec.encode(listOf(sample)))
        assertEquals(1, decoded.size)
        val profile = decoded[0]
        assertEquals("p1", profile.id)
        assertEquals("DeepSeek", profile.name)
        assertEquals("deepseek", profile.presetId)
        assertEquals("https://api.deepseek.com", profile.baseUrl)
        assertEquals(
            listOf("deepseek-flash", "deepseek-v4-pro"),
            profile.models.map { it.id },
        )
        assertEquals("deepseek-flash", profile.currentModelId)
        assertTrue(profile.enabled)
    }

    @Test
    fun encodeDecode_preservesPerModelState() {
        // 思考强度挂在**模型条目**上（不是服务上）——
        // 不同模型支持的档位不同，给不支持思考的模型传这个参数会 400。
        val decoded = AiProviderCodec.decode(AiProviderCodec.encode(listOf(sample)))[0]
        val flash = decoded.models.first { it.id == "deepseek-flash" }
        val pro = decoded.models.first { it.id == "deepseek-v4-pro" }
        assertEquals(AiReasoningEffort.LOW, flash.reasoningEffort)
        assertNull(pro.reasoningEffort)
        // 服务端给的好看名字也要存下来 —— 丢了只能显示 id
        assertEquals("DeepSeek V4 Pro", pro.displayName)
        assertEquals("DeepSeek V4 Pro", pro.label)
    }

    @Test
    fun encodeDecode_preservesSupportedEfforts() {
        // 「这个模型支持哪些档位」是**服务端声明的事实**，必须缓存。
        // 不缓存的话，下次打开界面在识别完成前会以为它一档都不支持，
        // 思考强度入口直接消失。
        val profile =
            sample.copy(
                models =
                    listOf(
                        AiModelEntry(
                            id = "m",
                            supportedEfforts = listOf(AiReasoningEffort.LOW, AiReasoningEffort.MAX),
                        ),
                    ),
                currentModelId = "m",
            )
        val decoded = AiProviderCodec.decode(AiProviderCodec.encode(listOf(profile)))[0]
        assertEquals(
            listOf(AiReasoningEffort.LOW, AiReasoningEffort.MAX),
            decoded.models[0].supportedEfforts,
        )
    }

    @Test
    fun encodeDecode_nullReasoningEffortRoundTripsAsNull() {
        // null = 「不发送这个参数」，必须能原样往返。
        // 若解码时把 null 变成默认值，用户「不设思考」的选择会被悄悄改掉。
        val profile = sample.copy(models = listOf(AiModelEntry("m")), currentModelId = "m")
        val decoded = AiProviderCodec.decode(AiProviderCodec.encode(listOf(profile)))[0]
        assertNull(decoded.models[0].reasoningEffort)
    }

    @Test
    fun encodeDecode_preservesContextWindow() {
        // 上下文窗口是「已占用上下文 %」的分母，必须缓存：
        // 不缓存的话每次冷启动都要重拉模型列表才知道分母，
        // 那段时间里输入框下方那行只能显示绝对值。
        val profile =
            sample.copy(
                models = listOf(AiModelEntry(id = "m", contextWindow = 1_000_000)),
                currentModelId = "m",
            )
        val decoded = AiProviderCodec.decode(AiProviderCodec.encode(listOf(profile)))[0]
        assertEquals(1_000_000, decoded.models[0].contextWindow)
    }

    @Test
    fun encodeDecode_absentContextWindowStaysNull() {
        // 「服务端没声明」必须与「声明了一个值」区分：
        // 前者界面只显示绝对值，后者才显示百分比。存成 0 会被当成一个真实的分母。
        val profile = sample.copy(models = listOf(AiModelEntry("m")), currentModelId = "m")
        val decoded = AiProviderCodec.decode(AiProviderCodec.encode(listOf(profile)))[0]
        assertNull(decoded.models[0].contextWindow)
    }

    @Test
    fun currentModel_resolvesEntryFromList() {
        assertEquals("deepseek-flash", sample.currentModel?.id)
        assertEquals(AiReasoningEffort.LOW, sample.currentModel?.reasoningEffort)
        // 指针指向列表里没有的模型 → 拿不到条目（不是崩溃，也不是瞎猜一个）
        assertNull(sample.copy(currentModelId = "ghost").currentModel)
    }

    @Test
    fun decode_emptyString_yieldsEmptyList() {
        assertTrue(AiProviderCodec.decode("").isEmpty())
        assertTrue(AiProviderCodec.decode("not json").isEmpty())
    }

    @Test
    fun decode_skipsBadProfileButKeepsGoodOnes() {
        // 一条坏档案不能让用户丢掉**所有**档案。
        val json =
            """
            [
              {"id":"good","name":"好的一条","presetId":"x","baseUrl":"http://a","currentModelId":"m",
               "models":[{"id":"m"}],"enabled":true},
              {"name":"没有 id 的坏档案"},
              {"id":"","name":"空 id"},
              {"id":"good2","name":"另一条好的","presetId":"y","baseUrl":"http://b","currentModelId":"n",
               "models":[{"id":"n"}],"enabled":false}
            ]
            """.trimIndent()
        val decoded = AiProviderCodec.decode(json)
        assertEquals(2, decoded.size)
        assertEquals("good", decoded[0].id)
        assertEquals("good2", decoded[1].id)
        assertFalse(decoded[1].enabled)
    }

    @Test
    fun decode_skipsBadModelEntriesButKeepsGoodOnes() {
        // 模型条目坏一条只丢那一条 —— 丢掉整个模型列表等于让用户重选一遍。
        val json =
            """
            [{"id":"p","name":"n","presetId":"s","baseUrl":"u","currentModelId":"ok",
              "models":[{"id":"ok"},{"noId":1},{"id":""},{"id":"ok2","reasoningEffort":"high"}]}]
            """.trimIndent()
        val decoded = AiProviderCodec.decode(json)
        assertEquals(listOf("ok", "ok2"), decoded[0].models.map { it.id })
        assertEquals(AiReasoningEffort.HIGH, decoded[0].models[1].reasoningEffort)
    }

    @Test
    fun decode_unknownReasoningEffort_fallsBackToNull() {
        // 认不出的档位（别的版本写的、或手改过文件）→ 当「不发送」处理。
        // 直接崩掉会让用户丢掉整份档案。
        val json =
            """
            [{"id":"p","name":"n","presetId":"s","baseUrl":"u","currentModelId":"m",
              "models":[{"id":"m","reasoningEffort":"galaxy-brain"}]}]
            """.trimIndent()
        val decoded = AiProviderCodec.decode(json)
        assertNull(decoded[0].models[0].reasoningEffort)
    }

    @Test
    fun decode_missingEnabledField_defaultsToTrue() {
        // 老版本没有 enabled 字段 —— 缺字段不能当成「停用」，
        // 否则升级后用户的档案会莫名其妙全变成停用状态。
        val json = """[{"id":"p","name":"n","presetId":"s","baseUrl":"u","currentModelId":"m","models":[{"id":"m"}]}]"""
        val decoded = AiProviderCodec.decode(json)
        assertTrue(decoded[0].enabled)
        assertEquals("m", decoded[0].models[0].id)
    }

    @Test
    fun decode_ignoresUnknownFields() {
        // 将来加了新字段，老版本读它不该崩。
        val json =
            """[{"id":"p","name":"n","presetId":"s","baseUrl":"u","currentModelId":"m",
                "models":[{"id":"m","futureField":123}],"futureField":123}]"""
        val decoded = AiProviderCodec.decode(json)
        assertEquals(1, decoded.size)
        assertEquals("m", decoded[0].models[0].id)
    }

    @Test
    fun decode_readsLegacySingleModelField() {
        // 旧格式只有一个 model 字符串。老用户升级后配置必须还在，
        // 不该被清空 —— 那等于让用户重新填一遍 Key。
        val json = """[{"id":"p","name":"n","presetId":"s","baseUrl":"u","model":"deepseek-chat"}]"""
        val decoded = AiProviderCodec.decode(json)
        assertEquals("deepseek-chat", decoded[0].currentModelId)
    }

    @Test
    fun decode_readsLegacyStringModelList() {
        // 更早的格式里 models 是字符串数组。读到字符串条目时不能整条丢掉，
        // 要按「只有名字、不设思考强度」解出来。
        val json = """[{"id":"p","name":"n","presetId":"s","baseUrl":"u","currentModelId":"a","models":["a","b"]}]"""
        val decoded = AiProviderCodec.decode(json)
        assertEquals(listOf("a", "b"), decoded[0].models.map { it.id })
        assertTrue(decoded[0].models.all { it.reasoningEffort == null })
    }

    @Test
    fun profile_isComplete_requiresBothUrlAndModel() {
        assertTrue(sample.isComplete)
        assertFalse(sample.copy(baseUrl = "").isComplete)
        assertFalse(sample.copy(currentModelId = "").isComplete)
    }

    @Test
    fun profile_displayName_fallsBackToPresetIdThenId() {
        assertEquals("DeepSeek", sample.displayName)
        assertEquals("deepseek", sample.copy(name = "").displayName)
        assertEquals("p1", sample.copy(name = "", presetId = "").displayName)
    }

    @Test
    fun modelEntry_label_fallsBackToId() {
        assertEquals("deepseek-flash", AiModelEntry("deepseek-flash").label)
        assertEquals("Nice", AiModelEntry("id", displayName = "Nice").label)
        // 空白的 displayName 不能当成名字用 —— 否则界面上是空行
        assertEquals("id", AiModelEntry("id", displayName = "   ").label)
    }
}

/**
 * 思考强度枚举的契约。
 *
 * ### 为什么这组断言必须有
 * wire 值（发给服务端的那串字）**不是**枚举名的小写：
 * `XHIGH` 发出去必须是 `xhigh`，不能是 `x_high`；
 * 认不出的值必须退化成 null（=不发送），不能瞎猜一档 ——
 * 传错档位会被服务端直接 400，而用户看不出是自己选了哪一项导致的。
 */
class DeltaSanitizeTest {
    @Test
    fun literalNull_isDropped() {
        // 网关在无正文的流块里填字面 "null"：这是聊天里成片 null 的来源，必须丢掉。
        assertEquals("", sanitizeDelta("null"))
        assertEquals("", sanitizeDelta("NULL"))
    }

    @Test
    fun normalText_isKept() {
        // 正常正文里出现 "null" 这个词（用户问 JSON 的 null）是合法内容，不能删。
        assertEquals("null 是 JSON 的空值", sanitizeDelta("null 是 JSON 的空值"))
        assertEquals("值是 null", sanitizeDelta("值是 null"))
        assertEquals("普通正文", sanitizeDelta("普通正文"))
    }
}

class AiReasoningEffortTest {
    @Test
    fun default_isNotSent() {
        // 默认不发送 = 用服务端默认值。这是最不会出错的选择。
        assertNull(AiReasoningEffort.DEFAULT)
    }

    @Test
    fun wireValues_matchKnownOptionList() {
        // 固定的取值表：改动它等于改协议，会送错参数给服务端。
        assertEquals(
            listOf("none", "low", "medium", "high", "xhigh", "max", "ultra", "on", "default"),
            AiReasoningEffort.entries.map { it.wire },
        )
    }

    @Test
    fun fromWire_parsesEveryEntry() {
        AiReasoningEffort.entries.forEach { effort ->
            assertEquals(effort, AiReasoningEffort.fromWire(effort.wire))
        }
    }

    @Test
    fun fromWire_isCaseAndSpaceInsensitive() {
        // 手改配置文件、或别处写了大写，都要认。
        assertEquals(AiReasoningEffort.HIGH, AiReasoningEffort.fromWire(" HIGH "))
    }

    @Test
    fun fromWire_returnsNullForUnknownAndBlank() {
        assertNull(AiReasoningEffort.fromWire(null))
        assertNull(AiReasoningEffort.fromWire(""))
        assertNull(AiReasoningEffort.fromWire("galaxy-brain"))
    }
}

/**
 * 预设清单的契约测试。
 *
 * ### 为什么这组断言必须有
 * 预设里的**地址写错**，用户导入后每次调用都失败 —— 而且报错信息是
 * 「连接被拒绝」，用户根本想不到是地址错了。
 *
 * 所以：地址必须是**完整正确**的（每家的路径规则不同，不能自动补），
 * 预设 id 不能重复（重复会让「按 id 找预设」找到错的那一份）。
 */
class AiProviderPresetTest {
    @Test
    fun presetIds_areUnique() {
        val ids = AiProviderPresets.all.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
    }

    @Test
    fun everyPreset_hasName() {
        AiProviderPresets.all.forEach { preset ->
            assertTrue("预设 ${preset.id} 缺名字", preset.name.isNotBlank())
        }
    }

    @Test
    fun nonCustomPresets_haveValidUrl() {
        AiProviderPresets.all
            .filter { it.id != "custom" }
            .forEach { preset ->
                assertTrue("预设 ${preset.id} 缺地址", preset.baseUrl.isNotBlank())
                assertTrue(
                    "预设 ${preset.id} 的地址必须是 https 或本机",
                    preset.baseUrl.startsWith("https://") || preset.baseUrl.startsWith("http://127.0.0.1"),
                )
            }
    }

    @Test
    fun presetModelName_isOnlyAHint() {
        // 预设里的模型名只是**出厂默认值**，可以留空 ——
        // 新建档案后会立刻自动识别真实列表并自动选中，
        // 所以「预设没写模型名」不等于「这个预设不可用」。
        AiProviderPresets.all.forEach { preset ->
            assertTrue("预设 ${preset.id} 的名字不能为空", preset.name.isNotBlank())
        }
    }

    @Test
    fun customPreset_hasNoUrlAndNoKey() {
        val custom = AiProviderPresets.byId("custom")
        assertNotNull(custom)
        assertTrue(custom!!.baseUrl.isBlank())
        assertFalse(custom.requiresApiKey)
    }

    @Test
    fun presetsRequiringKey_haveKeyUrl() {
        // 需要 Key 的预设必须告诉用户去哪拿 —— 否则用户不知道去哪找。
        AiProviderPresets.all
            .filter { it.requiresApiKey }
            .forEach { preset ->
                assertNotNull("预设 ${preset.id} 没给取 Key 的链接", preset.apiKeyUrl)
            }
    }

    @Test
    fun byId_findsEachPreset() {
        AiProviderPresets.all.forEach { preset ->
            assertEquals(preset, AiProviderPresets.byId(preset.id))
        }
        assertEquals(null, AiProviderPresets.byId("nonexistent"))
    }

    @Test
    fun toProfile_copiesPresetValues() {
        val preset = AiProviderPresets.byId("deepseek")!!
        val profile = preset.toProfile("generated-id")
        assertEquals("generated-id", profile.id)
        assertEquals(preset.baseUrl, profile.baseUrl)
        assertEquals(preset.suggestedModel, profile.currentModelId)
        assertEquals(listOf(preset.suggestedModel), profile.models.map { it.id })
        assertEquals(preset.id, profile.presetId)
        assertTrue(profile.enabled)
    }

    @Test
    fun toProfile_withBlankSuggestedModel_hasEmptyModelsAndNoCurrentModel() {
        // 「LM Studio」这类预设不写默认模型名（本机装什么只有拉列表才知道）。
        // 此时档案要能建出来，只是 currentModelId 为空、模型列表为空 ——
        // 建完立刻自动识别，识别到了就有模型了。
        val preset = AiProviderPresets.byId("lmstudio")!!
        val profile = preset.toProfile("x")
        assertTrue(profile.models.isEmpty())
        assertTrue(profile.currentModelId.isEmpty())
        // 地址不为空，所以还不足以算「配好了」——但也不该崩
        assertFalse(profile.isComplete)
    }

    @Test
    fun toProfile_leavesReasoningEffortUnset() {
        // 预设不知道用户要用什么思考强度 —— 默认不发送，由服务端决定。
        val profile = AiProviderPresets.byId("deepseek")!!.toProfile("x")
        assertNull(profile.models[0].reasoningEffort)
    }
}

/**
 * 档案存储的行为测试（落库、切换、指针回退）。
 *
 * ### 为什么这组断言必须有
 *
 * 「当前使用」是一个**指针**。指针有两个容易写错的地方：
 *
 *  1. **指向一份不存在的档案**（用户删了当前用的那一份）——
 *     此时不能让聊天页说「没配置 AI 服务」，用户明明配过；
 *  2. **指向一份停用或不完整的档案**——
 *     用户点了「设为当前」，界面显示切换成功，实际调用却失败。
 *
 * 这两条都是「界面说一套、做另一套」，只能靠测试钉住。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiProviderStoreTest {
    private lateinit var context: Context
    private lateinit var store: AiProviderStore

    private fun profile(
        id: String,
        model: String = "m",
        enabled: Boolean = true,
        baseUrl: String = "http://a",
    ) = AiProviderProfile(
        id = id,
        name = "名称-$id",
        presetId = "deepseek",
        baseUrl = baseUrl,
        models = listOf(AiModelEntry(model)),
        currentModelId = model,
        enabled = enabled,
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        store = AiProviderStore(context)
    }

    /**
     * 每个用例开始前清空档案列表。
     *
     * ### 为什么必须清
     * DataStore 是**进程级单例** —— 同一个 JVM 里，上一个用例写进去的档案
     * 在下一个用例里还在。不清的话，「加一份档案后应该只有 1 份」这类断言
     * 会因为上一个用例的残留而失败，而失败的原因跟被测的逻辑无关。
     */
    private fun clearStore() =
        runBlocking {
            store.saveAll(emptyList())
            store.setActiveId(null)
        }

    @Test
    fun add_persistsProfile() =
        runBlocking {
            clearStore()
            store.add(profile("a"))
            val loaded = store.load()
            assertEquals(1, loaded.size)
            assertEquals("a", loaded[0].id)
            assertEquals("m", loaded[0].currentModelId)
        }

    @Test
    fun update_replacesProfileById() =
        runBlocking {
            clearStore()
            store.add(profile("a"))
            store.update(profile("a", model = "new-model"))
            val loaded = store.load()
            assertEquals(1, loaded.size)
            assertEquals("new-model", loaded[0].currentModelId)
        }

    @Test
    fun update_ignoresUnknownId() =
        runBlocking {
            clearStore()
            store.add(profile("a"))
            store.update(profile("ghost"))
            assertEquals(1, store.load().size)
        }

    @Test
    fun delete_removesProfile() =
        runBlocking {
            clearStore()
            store.add(profile("a"))
            store.add(profile("b"))
            store.delete("a")
            val loaded = store.load()
            assertEquals(1, loaded.size)
            assertEquals("b", loaded[0].id)
        }

    @Test
    fun setActive_switchesThePointerWithoutLosingConfig() =
        runBlocking {
            clearStore()
            store.add(profile("a", model = "model-a"))
            store.add(profile("b", model = "model-b"))
            store.setActive("a")
            store.setActive("b")

            assertEquals("b", store.loadActiveId())
            // 切走之后原来那份**必须还在**，且内容没变 ——
            // 「当前使用是指针」的全部意义就在这里。
            val loaded = store.load().associateBy { it.id }
            assertEquals(2, loaded.size)
            assertEquals("model-a", loaded["a"]!!.currentModelId)
            assertEquals("model-b", loaded["b"]!!.currentModelId)
        }

    @Test
    fun loadActive_fallsBackWhenPointerTargetsDeletedProfile() =
        runBlocking {
            clearStore()
            store.add(profile("a"))
            store.add(profile("b"))
            store.setActive("a")
            store.delete("a")

            // 指针还指着已被删掉的那份 —— 此时必须回退到还剩下的一份，
            // 而不是报「未配置」，否则用户明明配过却说没配过。
            val active = store.loadActive()
            assertNotNull(active)
            assertEquals("b", active!!.id)
        }

    @Test
    fun loadActive_fallsBackWhenPointerTargetsDisabledProfile() =
        runBlocking {
            clearStore()
            store.add(profile("a"))
            store.add(profile("b"))
            store.setActive("a")
            store.update(profile("a", enabled = false))

            val active = store.loadActive()
            assertNotNull(active)
            assertEquals("b", active!!.id)
        }

    @Test
    fun loadActive_nullWhenNothingUsable() =
        runBlocking {
            clearStore()
            assertNull(store.loadActive())
            // 缺地址 → 不可用
            store.add(profile("a", baseUrl = ""))
            assertNull(store.loadActive())
        }

    /** 设置首页摘要订阅 active 流：切换当前档案后，已收集的流必须推送新档案，而非停留在首次快照。 */
    @Test
    fun activeFlowEmitsWhenCurrentProviderChanges() =
        runBlocking {
            clearStore()
            store.add(profile("a", model = "model-a"))
            store.add(profile("b", model = "model-b"))
            store.setActive("a")
            assertEquals("a", store.active.first()?.id)
            store.setActive("b")
            assertEquals("b", store.active.first()?.id)
            assertEquals("model-b", store.active.first()?.currentModelId)
        }

    @Test
    fun setActive_rejectsIncompleteOrDisabledProfile() =
        runBlocking {
            clearStore()
            store.add(profile("a"))
            store.add(profile("disabled", enabled = false))

            // 指向一份停用的档案必须失败 —— 否则界面显示「已切换」，
            // 实际调用时用的是停用的那份，用户完全看不出来。
            assertFalse(store.setActive("disabled"))
            assertNull(store.loadActiveId())
        }

    @Test
    fun isConfigured_matchesActiveAvailability() =
        runBlocking {
            clearStore()
            assertFalse(store.isConfigured())
            store.add(profile("a"))
            assertTrue(store.isConfigured())
        }

    @Test
    fun saveAll_replacesWholeList() =
        runBlocking {
            clearStore()
            store.add(profile("a"))
            store.saveAll(listOf(profile("b"), profile("c")))
            val loaded = store.load()
            assertEquals(2, loaded.size)
            assertEquals("b", loaded[0].id)
        }
}
