package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.GetAppActionTool
import com.dhhxfggg.pjm.domain.ai.tool.ListAppActionsTool
import com.dhhxfggg.pjm.domain.ai.tool.RunAppActionTool
import com.dhhxfggg.pjm.domain.audio.AudioEffectScope
import com.dhhxfggg.pjm.domain.audio.AudioEqAction
import com.dhhxfggg.pjm.domain.audio.AudioEqParseResult
import com.dhhxfggg.pjm.domain.audio.AudioEqPatchParser
import com.dhhxfggg.pjm.domain.audio.AudioEqRuntime
import com.dhhxfggg.pjm.domain.audio.AudioPresets
import com.dhhxfggg.pjm.domain.capability.AppActionRegistry
import com.dhhxfggg.pjm.domain.capability.AppActionResult
import com.dhhxfggg.pjm.domain.util.AudioSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AI 音频能力 audio.equalizer：发现、读取、执行都走现有 AppAction 目录与 [AudioSettings] 唯一所有者。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudioEqActionTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun action() = AudioEqAction(context)

    private fun args(json: String): Map<String, kotlinx.serialization.json.JsonElement> = Json.parseToJsonElement(json).jsonObject

    private suspend fun run(json: String): AppActionResult = action().execute(args(json))

    @Before
    fun clean() {
        context
            .getSharedPreferences("pjm_audio", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        AudioSettings.setBypass(false)
        AudioEqRuntime.globalActive = false
        AudioSettings.init(context)
    }

    @Test
    fun descriptorIsWritableSettingsActionWithJsonSchema() {
        val d = action().descriptor
        assertEquals(AudioEqAction.ID, d.id)
        assertFalse("必须可写", d.readOnly)
        assertEquals("每次执行都要经过用户批准", AiActionClass.SETTINGS, d.actionClass)
        val schema = Json.parseToJsonElement(d.parameters).jsonObject
        val props = schema["properties"]!!.jsonObject
        assertTrue(props.containsKey("gainsDb"))
        assertTrue(props.containsKey("preset"))
        assertTrue(props.containsKey("enabled"))
        assertTrue(props.containsKey("bassBoostDb"))
        assertTrue(props.containsKey("limiterEnabled"))
        assertTrue(props.containsKey("balance"))
    }

    @Test
    fun readReportsCurrentStateIncludingDefaults() =
        runBlocking {
            val state = action().read().jsonObject
            assertFalse(state["enabled"]!!.jsonPrimitive.content.toBoolean())
            assertEquals(AudioPresets.FLAT_ID, state["presetId"]!!.jsonPrimitive.content)
            assertEquals(10, (state["gainsDb"] as JsonArray).size)
            assertEquals(10, (state["bands"] as JsonArray).size)
            assertEquals("31.25", (state["bands"] as JsonArray)[0].jsonObject["hz"]!!.jsonPrimitive.content)
            assertEquals("16 kHz", (state["bands"] as JsonArray)[9].jsonObject["label"]!!.jsonPrimitive.content)
            assertEquals("0.0", state["bassBoostDb"]!!.jsonPrimitive.content)
            assertEquals("100.0", state["bassFreqHz"]!!.jsonPrimitive.content)
            assertFalse(state["limiterEnabled"]!!.jsonPrimitive.content.toBoolean())
            assertEquals("PJM_ONLY", state["scope"]!!.jsonPrimitive.content)
        }

    @Test
    fun applyPresetAndEnableChangesOnlyRequestedFields() =
        runBlocking {
            val result = run("""{"enabled":true,"preset":"builtin_rock"}""")
            assertTrue("result=$result", result is AppActionResult.Ok)
            val s = AudioSettings.state.value
            assertTrue(s.enabled)
            assertEquals("builtin_rock", s.selectedPresetId)
            assertEquals(AudioPresets.find("builtin_rock")!!.gainsDb, s.gainsDb)
            assertTrue("未传入的字段保持不变", s.autoHeadroom)
            assertEquals(0.0, s.bassBoostDb, 0.0)
            // 运行时快照同步生效
            assertTrue(AudioEqRuntime.snapshot.enabled)
            assertEquals(s.gainsDb[0], AudioEqRuntime.snapshot.gainsDb[0], 0.0)
        }

    @Test
    fun presetDoesNotTurnOnEqualizerImplicitly() =
        runBlocking {
            val result = run("""{"preset":"builtin_vocal"}""")
            assertTrue("result=$result", result is AppActionResult.Ok)
            assertFalse("套用预设不应偷偷打开总开关", AudioSettings.state.value.enabled)
            assertEquals("builtin_vocal", AudioSettings.state.value.selectedPresetId)
        }

    @Test
    fun customPresetCanBeAppliedByName() =
        runBlocking {
            AudioSettings.setGainsDb(context, listOf(1.0, 2.0, 3.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
            AudioSettings.saveCustomPreset(context, "我的夜间")
            AudioSettings.resetEqualizer(context)
            val result = run("""{"preset":"我的夜间"}""")
            assertTrue("result=$result", result is AppActionResult.Ok)
            assertEquals(listOf(1.0, 2.0, 3.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0), AudioSettings.state.value.gainsDb)
        }

    @Test
    fun gainsArrayMustBeTenNumbersAndWritesDraft() =
        runBlocking {
            val ok = run("""{"gainsDb":[3,2,1,0,-1,-2,-1,0,1,2]}""")
            assertTrue("result=$ok", ok is AppActionResult.Ok)
            val s = AudioSettings.state.value
            assertEquals(listOf(3.0, 2.0, 1.0, 0.0, -1.0, -2.0, -1.0, 0.0, 1.0, 2.0), s.gainsDb)
            assertEquals("写入曲线后成为未保存草稿", AudioSettings.DRAFT_PRESET_ID, s.selectedPresetId)
            assertFalse("不会自动开启", s.enabled)
            val short = run("""{"gainsDb":[1,2,3]}""")
            assertTrue(short is AppActionResult.Failed)
            val outOfRange = run("""{"gainsDb":[20,0,0,0,0,0,0,0,0,0]}""")
            assertTrue(outOfRange is AppActionResult.Failed)
            val notNumber = run("""{"gainsDb":[1,2,3,4,5,6,7,8,9,"x"]}""")
            assertTrue(notNumber is AppActionResult.Failed)
            assertEquals("失败不应改动状态", listOf(3.0, 2.0, 1.0, 0.0, -1.0, -2.0, -1.0, 0.0, 1.0, 2.0), AudioSettings.state.value.gainsDb)
        }

    @Test
    fun tuningFieldsUpdateTogetherAndIndependentlyOfEqualizerSwitch() =
        runBlocking {
            val result =
                run(
                    """{"bassBoostDb":6,"bassFreqHz":120,"limiterEnabled":true,"limiterThresholdDb":-3,"limiterReleaseMs":150,"balance":-0.5,"preampDb":-2,"autoHeadroom":false,"scope":"ALL_APPS"}""",
                )
            assertTrue("result=$result", result is AppActionResult.Ok)
            val s = AudioSettings.state.value
            assertEquals(6.0, s.bassBoostDb, 0.0)
            assertEquals(120.0, s.bassFreqHz, 0.0)
            assertTrue(s.limiterEnabled)
            assertEquals(-3.0, s.limiterThresholdDb, 0.0)
            assertEquals(150.0, s.limiterReleaseMs, 0.0)
            assertEquals(-0.5, s.balance, 0.0)
            assertEquals(-2.0, s.preampDb, 0.0)
            assertFalse(s.autoHeadroom)
            assertEquals(AudioEffectScope.ALL_APPS, s.scope)
            assertFalse("高级音效独立于均衡开关", s.enabled)
            assertEquals(s.bassBoostDb, AudioEqRuntime.snapshot.bassBoostDb, 0.0)
        }

    @Test
    fun outOfRangeNumbersAreRejectedWithoutPartialWrites() =
        runBlocking {
            val result = run("""{"enabled":true,"bassBoostDb":13}""")
            assertTrue("result=$result", result is AppActionResult.Failed)
            assertTrue("整批拒绝，enabled 也不能被改", !AudioSettings.state.value.enabled)
            assertTrue(run("""{"preampDb":13}""") is AppActionResult.Failed)
            assertTrue(run("""{"bassFreqHz":50}""") is AppActionResult.Failed)
            assertTrue(run("""{"limiterThresholdDb":-30}""") is AppActionResult.Failed)
            assertTrue(run("""{"limiterReleaseMs":10}""") is AppActionResult.Failed)
            assertTrue(run("""{"balance":1.5}""") is AppActionResult.Failed)
            assertTrue(run("""{"scope":"SOMEWHERE"}""") is AppActionResult.Failed)
        }

    @Test
    fun wrongTypesUnknownKeysAndEmptyCallsAreRejected() =
        runBlocking {
            assertTrue(run("{}") is AppActionResult.Failed)
            assertTrue(run("""{"enabled":"true"}""") is AppActionResult.Failed)
            assertTrue(run("""{"enabled":1}""") is AppActionResult.Failed)
            assertTrue(run("""{"bassBoostDb":"6"}""") is AppActionResult.Failed)
            assertTrue(run("""{"bassBoostDb":null}""") is AppActionResult.Failed)
            assertTrue(run("""{"volume":0.5}""") is AppActionResult.Failed)
            assertTrue(run("""{"preset":"builtin_rock","gainsDb":[0,0,0,0,0,0,0,0,0,0]}""") is AppActionResult.Failed)
            assertTrue(run("""{"preset":"nope"}""") is AppActionResult.Failed)
            assertTrue(run("""{"preset":""}""") is AppActionResult.Failed)
            assertTrue(run("""{"reset":"everything"}""") is AppActionResult.Failed)
            assertTrue(run("""{"reset":"equalizer","enabled":true}""") is AppActionResult.Failed)
            assertEquals("全部拒绝后仍为默认", AudioPresets.FLAT_ID, AudioSettings.state.value.selectedPresetId)
        }

    @Test
    fun resetActionsRestoreDefaultsWithoutTouchingOtherGroups() =
        runBlocking {
            AudioSettings.setEqualizerEnabled(context, true)
            AudioSettings.selectPreset(context, AudioPresets.find("builtin_rock")!!)
            AudioSettings.setPreampDb(context, 4.0)
            AudioSettings.setBassBoostDb(context, 5.0)
            AudioSettings.setLimiterEnabled(context, true)
            AudioSettings.setBalance(context, 0.4)
            assertTrue(run("""{"reset":"equalizer"}""") is AppActionResult.Ok)
            assertTrue("恢复均衡器默认不动总开关", AudioSettings.state.value.enabled)
            assertTrue(
                AudioSettings.state.value.gainsDb
                    .all { it == 0.0 },
            )
            assertEquals(AudioPresets.FLAT_ID, AudioSettings.state.value.selectedPresetId)
            assertEquals("恢复均衡器默认不动高级音效", 5.0, AudioSettings.state.value.bassBoostDb, 0.0)
            assertTrue(run("""{"reset":"tuning"}""") is AppActionResult.Ok)
            assertEquals(0.0, AudioSettings.state.value.bassBoostDb, 0.0)
            assertFalse(AudioSettings.state.value.limiterEnabled)
            assertEquals(0.0, AudioSettings.state.value.balance, 0.0)
            assertTrue("重置高级音效不动均衡开关", AudioSettings.state.value.enabled)
        }

    @Test
    fun statePersistsAcrossReload() =
        runBlocking {
            assertTrue(run("""{"enabled":true,"preset":"builtin_jazz","bassBoostDb":3,"limiterEnabled":true}""") is AppActionResult.Ok)
            AudioSettings.init(context)
            val s = AudioSettings.state.value
            assertTrue(s.enabled)
            assertEquals("builtin_jazz", s.selectedPresetId)
            assertEquals(3.0, s.bassBoostDb, 0.0)
            assertTrue(s.limiterEnabled)
        }

    @Test
    fun toolsDiscoverReadAndRunTheSameAction() =
        runBlocking {
            val registry = AppActionRegistry(setOf(action()))
            val listed = ListAppActionsTool(registry).execute(emptyMap()) as ToolEnvelope.Ok
            assertTrue("list 应包含 audio.equalizer: ${listed.payload}", listed.payload.toString().contains("audio.equalizer"))
            val got = GetAppActionTool(registry).execute(mapOf("id" to JsonPrimitive(AudioEqAction.ID))) as ToolEnvelope.Ok
            assertTrue(got.payload.toString().contains("\"enabled\":false"))
            val ran =
                RunAppActionTool(registry).execute(
                    mapOf("id" to JsonPrimitive(AudioEqAction.ID), "arguments" to JsonPrimitive("""{"preset":"builtin_bass","enabled":true}""")),
                )
            assertTrue("result=$ran", ran is ToolEnvelope.Ok)
            assertEquals("builtin_bass", AudioSettings.state.value.selectedPresetId)
            assertTrue(AudioSettings.state.value.enabled)
            val bad = RunAppActionTool(registry).execute(mapOf("id" to JsonPrimitive(AudioEqAction.ID), "arguments" to JsonPrimitive("""{"gainsDb":[1,2]}""")))
            assertTrue(bad is ToolEnvelope.Error)
        }

    @Test
    fun parserRejectsMissingPresetWithActionableList() {
        val result = AudioEqPatchParser.parse(mapOf("preset" to JsonPrimitive("missing")), AudioSettings.state.value)
        assertTrue(result is AudioEqParseResult.Invalid)
        val message = (result as AudioEqParseResult.Invalid).message
        assertTrue(message, message.contains("builtin_rock"))
        assertTrue(message, message.contains("builtin_night"))
    }
}
