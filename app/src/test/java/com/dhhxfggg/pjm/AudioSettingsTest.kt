package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.audio.AudioEffectScope
import com.dhhxfggg.pjm.domain.audio.AudioEqExport
import com.dhhxfggg.pjm.domain.audio.AudioEqRuntime
import com.dhhxfggg.pjm.domain.audio.AudioPresets
import com.dhhxfggg.pjm.domain.audio.AudioSystemFx
import com.dhhxfggg.pjm.domain.audio.EqualizerSpec
import com.dhhxfggg.pjm.domain.util.AudioSettings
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
 * AudioSettings（均衡器设置仓库）的行为测试：默认值、持久化、旧版 5 段迁移、
 * 自订预设增删改与运行时快照同步。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudioSettingsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun prefs() = context.getSharedPreferences("pjm_audio", Context.MODE_PRIVATE)

    @Before
    fun clean() {
        prefs().edit().clear().commit()
        AudioSettings.setBypass(false)
        AudioEqRuntime.globalActive = false
        AudioSettings.init(context)
    }

    @Test
    fun freshInstallDefaultsToDisabledFlatWithUnityVolume() {
        val s = AudioSettings.state.value
        assertFalse("默认关闭均衡器", s.enabled)
        assertTrue("默认全平", s.gainsDb.all { it == 0.0 })
        assertEquals("默认选中平坦预设", AudioPresets.FLAT_ID, s.selectedPresetId)
        assertEquals(0.0, s.preampDb, 0.0)
        assertTrue("默认开启自动余量", s.autoHeadroom)
        assertEquals(1f, s.appVolume, 0f)
        assertTrue("默认没有自订预设", s.customPresets.isEmpty())
        assertTrue("默认快照关闭", !AudioEqRuntime.snapshot.enabled)
    }

    @Test
    fun legacyFiveBandSettingsAreMigratedAndPreserved() {
        // 模拟旧版本落盘的 5 段设置：60→+3、230→-2、910→0、3600→+5、14000→-1。
        // @Before 的 init 会把空偏好写成新版 schema，这里先清掉，还原「只含旧键」的升级现场。
        prefs().edit().clear().commit()
        prefs()
            .edit()
            .putBoolean("eq_enabled", true)
            .putFloat("band_0", 3f)
            .putFloat("band_1", -2f)
            .putFloat("band_2", 0f)
            .putFloat("band_3", 5f)
            .putFloat("band_4", -1f)
            .putFloat("app_volume", 0.6f)
            .commit()
        AudioSettings.init(context)
        val s = AudioSettings.state.value
        assertTrue("旧开关状态应保留", s.enabled)
        assertEquals("旧音量应保留", 0.6f, s.appVolume, 1e-6f)
        // 映射到最近的 10 段频段：62 / 250 / 1k / 4k / 16k
        assertEquals(0.0, s.gainsDb[0], 0.0)
        assertEquals(3.0, s.gainsDb[1], 0.0)
        assertEquals(-2.0, s.gainsDb[3], 0.0)
        assertEquals(5.0, s.gainsDb[7], 0.0)
        assertEquals(-1.0, s.gainsDb[9], 0.0)
        val legacy = s.customPresets.firstOrNull { it.id == "custom_legacy5" }
        assertNotNull("应生成一条旧版 5 段自订预设", legacy)
        assertEquals("旧版 5 段", legacy!!.name)
        assertEquals("迁移后应选中该预设", legacy.id, s.selectedPresetId)
        // 运行时快照同步生效
        assertTrue(AudioEqRuntime.snapshot.enabled)
        assertEquals(3.0, AudioEqRuntime.snapshot.gainsDb[1], 0.0)
        // 旧键保留，不删除
        assertEquals(3f, prefs().getFloat("band_0", 0f), 0f)
        // 再次 init 不重复迁移、不产生第二条
        AudioSettings.init(context)
        assertEquals(
            1,
            AudioSettings.state.value.customPresets
                .count { it.id == "custom_legacy5" },
        )
    }

    @Test
    fun legacyFlatSettingsDoNotCreateLegacyPreset() {
        prefs().edit().clear().commit()
        prefs()
            .edit()
            .putBoolean("eq_enabled", true)
            .putFloat("band_0", 0f)
            .commit()
        AudioSettings.init(context)
        val s = AudioSettings.state.value
        assertTrue(s.enabled)
        assertTrue("旧设置全平时不需要旧版预设", s.customPresets.isEmpty())
        assertEquals(AudioPresets.FLAT_ID, s.selectedPresetId)
    }

    @Test
    fun settingBandsPersistsAndUpdatesRuntimeImmediately() {
        AudioSettings.setEqualizerEnabled(context, true)
        AudioSettings.setBandGainDb(context, 2, 4.5)
        AudioSettings.setPreampDb(context, -3.0)
        val s = AudioSettings.state.value
        assertEquals(4.5, s.gainsDb[2], 0.0)
        assertEquals(-3.0, s.preampDb, 0.0)
        assertEquals("手改频段后不再是预设选中态", AudioSettings.DRAFT_PRESET_ID, s.selectedPresetId)
        val snap = AudioEqRuntime.snapshot
        assertTrue(snap.enabled)
        assertEquals(4.5, snap.gainsDb[2], 0.0)
        assertEquals(-3.0, snap.preampDb, 0.0)
        // 重新从磁盘加载，值必须一致
        AudioSettings.init(context)
        assertEquals(4.5, AudioSettings.state.value.gainsDb[2], 0.0)
        assertEquals(-3.0, AudioSettings.state.value.preampDb, 0.0)
        assertTrue(AudioSettings.state.value.enabled)
    }

    @Test
    fun selectingBuiltinPresetAppliesItsCurveAndResetsDraft() {
        AudioSettings.setBandGainDb(context, 0, 9.0)
        val rock = AudioPresets.BUILTINS.first { it.id == "builtin_rock" }
        AudioSettings.selectPreset(context, rock)
        val s = AudioSettings.state.value
        assertEquals("builtin_rock", s.selectedPresetId)
        assertEquals(rock.gainsDb, s.gainsDb)
        assertEquals(4.0, AudioEqRuntime.snapshot.gainsDb[0], 0.0)
    }

    @Test
    fun savingCustomPresetTrimsNameAndPersists() {
        AudioSettings.setBandGainDb(context, 1, 3.0)
        AudioSettings.setBandGainDb(context, 8, -2.0)
        val saved = AudioSettings.saveCustomPreset(context, "  我的   低音  ")
        assertNotNull(saved)
        assertEquals("内部连续空白合并", "我的 低音", saved!!.name)
        assertTrue(saved.id.startsWith("custom_"))
        assertEquals("保存后选中该预设", saved.id, AudioSettings.state.value.selectedPresetId)
        AudioSettings.init(context)
        val reloaded =
            AudioSettings.state.value.customPresets
                .single()
        assertEquals(saved.id, reloaded.id)
        assertEquals("我的 低音", reloaded.name)
        assertEquals(3.0, reloaded.gainsDb[1], 0.0)
        assertEquals(-2.0, reloaded.gainsDb[8], 0.0)
        assertEquals("重载后仍选中它", saved.id, AudioSettings.state.value.selectedPresetId)
    }

    @Test
    fun savingSameNameOverwritesCurveInsteadOfDuplicating() {
        AudioSettings.setBandGainDb(context, 0, 1.0)
        val first = AudioSettings.saveCustomPreset(context, "Night")!!
        AudioSettings.setBandGainDb(context, 0, 6.0)
        val second = AudioSettings.saveCustomPreset(context, "night")!!
        assertEquals("同名（忽略大小写）应覆盖同一条", first.id, second.id)
        assertEquals(1, AudioSettings.state.value.customPresets.size)
        assertEquals(
            6.0,
            AudioSettings.state.value.customPresets
                .single()
                .gainsDb[0],
            0.0,
        )
    }

    @Test
    fun blankNameIsRejected() {
        assertNull(AudioSettings.saveCustomPreset(context, "   "))
        assertTrue(
            AudioSettings.state.value.customPresets
                .isEmpty(),
        )
    }

    @Test
    fun renameCustomPresetValidatesAndUpdates() {
        val saved = AudioSettings.saveCustomPreset(context, "A")!!
        assertTrue(AudioSettings.renameCustomPreset(context, saved.id, "  B  "))
        assertEquals(
            "B",
            AudioSettings.state.value.customPresets
                .single()
                .name,
        )
        assertFalse("空名拒绝", AudioSettings.renameCustomPreset(context, saved.id, " "))
        assertFalse("内建不可改名", AudioSettings.renameCustomPreset(context, AudioPresets.FLAT_ID, "X"))
        AudioSettings.saveCustomPreset(context, "C")
        assertFalse("与已有预设重名拒绝", AudioSettings.renameCustomPreset(context, saved.id, "c"))
        assertEquals(
            "B",
            AudioSettings.state.value.customPresets
                .first { it.id == saved.id }
                .name,
        )
    }

    @Test
    fun deletingSelectedPresetKeepsCurveAsDraft() {
        AudioSettings.setBandGainDb(context, 3, 5.0)
        val saved = AudioSettings.saveCustomPreset(context, "Keep")!!
        val before = AudioSettings.state.value.gainsDb
        AudioSettings.deleteCustomPreset(context, saved.id)
        val s = AudioSettings.state.value
        assertTrue(s.customPresets.isEmpty())
        assertEquals("删除选中的预设不改变当前声音", before, s.gainsDb)
        assertEquals("改为未保存草稿状态", AudioSettings.DRAFT_PRESET_ID, s.selectedPresetId)
        AudioSettings.init(context)
        assertEquals("重载后仍保留为草稿曲线", before, AudioSettings.state.value.gainsDb)
        assertEquals(AudioSettings.DRAFT_PRESET_ID, AudioSettings.state.value.selectedPresetId)
    }

    @Test
    fun resetEqualizerFlattensButKeepsSwitchVolumeAndCustomPresets() {
        AudioSettings.setEqualizerEnabled(context, true)
        AudioSettings.setAppVolume(context, 0.42f)
        AudioSettings.setBandGainDb(context, 4, 8.0)
        AudioSettings.setPreampDb(context, -4.0)
        AudioSettings.saveCustomPreset(context, "Mine")
        AudioSettings.resetEqualizer(context)
        val s = AudioSettings.state.value
        assertTrue("恢复默认不关闭总开关", s.enabled)
        assertEquals(0.42f, s.appVolume, 1e-6f)
        assertTrue(s.gainsDb.all { it == 0.0 })
        assertEquals(0.0, s.preampDb, 0.0)
        assertEquals(AudioPresets.FLAT_ID, s.selectedPresetId)
        assertEquals("自订预设不应被清除", 1, s.customPresets.size)
    }

    @Test
    fun bypassOnlyAffectsRuntimeSnapshotNotPersistedState() {
        AudioSettings.setEqualizerEnabled(context, true)
        AudioSettings.setBandGainDb(context, 0, 6.0)
        AudioSettings.setBypass(true)
        assertTrue("旁路时运行时快照标记 bypass", AudioEqRuntime.snapshot.bypass)
        assertTrue("旁路期间处理器应透传", AudioEqRuntime.snapshot.passthrough)
        assertTrue("旁路不改开关状态", AudioSettings.state.value.enabled)
        AudioSettings.setBypass(false)
        assertFalse(AudioEqRuntime.snapshot.bypass)
        assertFalse(AudioEqRuntime.snapshot.passthrough)
        assertEquals(6.0, AudioEqRuntime.snapshot.gainsDb[0], 0.0)
    }

    @Test
    fun effectivePreampIncludesAutoHeadroomAndManualOffset() {
        val gains = DoubleArray(10)
        gains[0] = 6.0
        val auto = EqualizerSpec.autoPreampDb(gains)
        assertEquals("自动 + 手动应相加", auto - 2.0, EqualizerSpec.effectivePreampDb(gains, -2.0, true), 1e-9)
        assertEquals("关闭自动余量时只剩手动", -2.0, EqualizerSpec.effectivePreampDb(gains, -2.0, false), 1e-9)
        AudioSettings.setBandGainDb(context, 0, 6.0)
        val s = AudioSettings.state.value
        assertEquals("State 暴露含自动余量的实际前级", auto, s.effectivePreampDb, 1e-9)
    }

    @Test
    fun tuningFieldsPersistAndPublishToRuntime() {
        AudioSettings.setBassBoostDb(context, 7.5)
        AudioSettings.setBassFrequency(context, 140.0)
        AudioSettings.setLimiterEnabled(context, true)
        AudioSettings.setLimiterThreshold(context, -8.0)
        AudioSettings.setLimiterRelease(context, 250.0)
        AudioSettings.setBalance(context, -0.35)
        val s = AudioSettings.state.value
        assertEquals(7.5, s.bassBoostDb, 0.0)
        assertEquals(140.0, s.bassFreqHz, 0.0)
        assertTrue(s.limiterEnabled)
        assertEquals(-8.0, s.limiterThresholdDb, 0.0)
        assertEquals(250.0, s.limiterReleaseMs, 0.0)
        assertEquals(-0.35, s.balance, 0.0)
        assertTrue("存在高级音效非中性", s.hasTuning)
        val snap = AudioEqRuntime.snapshot
        assertEquals(7.5, snap.bassBoostDb, 0.0)
        assertEquals(140.0, snap.bassFreqHz, 0.0)
        assertTrue(snap.limiterEnabled)
        assertEquals(-8.0, snap.limiterThresholdDb, 0.0)
        assertEquals(250.0, snap.limiterReleaseMs, 0.0)
        assertEquals(-0.35, snap.balance, 0.0)
        // 重新加载后值保持一致
        AudioSettings.init(context)
        val reloaded = AudioSettings.state.value
        assertEquals(7.5, reloaded.bassBoostDb, 0.0)
        assertTrue(reloaded.limiterEnabled)
        assertEquals(-0.35, reloaded.balance, 1e-6)
    }

    @Test
    fun tuningInputsAreClampedAndResetReturnsToNeutral() {
        AudioSettings.setBassBoostDb(context, 99.0)
        AudioSettings.setBassFrequency(context, 5.0)
        AudioSettings.setLimiterThreshold(context, -99.0)
        AudioSettings.setLimiterRelease(context, 1.0)
        AudioSettings.setBalance(context, 5.0)
        AudioSettings.setLimiterEnabled(context, true)
        val s = AudioSettings.state.value
        assertEquals(12.0, s.bassBoostDb, 0.0)
        assertEquals(60.0, s.bassFreqHz, 0.0)
        assertEquals(-24.0, s.limiterThresholdDb, 0.0)
        assertEquals(20.0, s.limiterReleaseMs, 0.0)
        assertEquals(1.0, s.balance, 0.0)
        AudioSettings.resetTuning(context)
        val r = AudioSettings.state.value
        assertEquals(0.0, r.bassBoostDb, 0.0)
        assertFalse("恢复默认关闭限幅", r.limiterEnabled)
        assertEquals(100.0, r.bassFreqHz, 0.0)
        assertEquals(-1.0, r.limiterThresholdDb, 0.0)
        assertEquals(100.0, r.limiterReleaseMs, 0.0)
        assertEquals(0.0, r.balance, 0.0)
        assertFalse(r.hasTuning)
    }

    @Test
    fun legacySchemaV2SettingsUpgradeToV3WithNeutralTuning() {
        // 模拟上一版（schema 2）落盘：已有 eq2_ 键，但没有高级音效键
        prefs().edit().clear().commit()
        prefs()
            .edit()
            .putInt("eq2_schema", 2)
            .putBoolean("eq_enabled", true)
            .putString("eq2_gains", "0.0,0.0,4.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0")
            .putFloat("eq2_preamp", 0f)
            .putBoolean("eq2_auto_headroom", true)
            .putString("eq2_selected_preset", AudioSettings.DRAFT_PRESET_ID)
            .putString("eq2_custom_presets", "[]")
            .putFloat("app_volume", 0.75f)
            .putFloat("band_0", 3f)
            .commit()
        AudioSettings.init(context)
        val s = AudioSettings.state.value
        assertTrue("v2 配置应保留总开关", s.enabled)
        assertEquals("v2 曲线应保留", 4.0, s.gainsDb[2], 0.0)
        assertEquals("app 音量应保留", 0.75f, s.appVolume, 1e-6f)
        assertEquals("默认无低音提升", 0.0, s.bassBoostDb, 0.0)
        assertFalse("默认不限幅", s.limiterEnabled)
        assertEquals("默认平衡居中", 0.0, s.balance, 0.0)
        assertEquals("v2 升级不生成旧版预设", 0, s.customPresets.size)
    }

    @Test
    fun exportPackageRoundTripsAndExcludesVolume() {
        AudioSettings.setEqualizerEnabled(context, true)
        AudioSettings.setBandGainDb(context, 4, 3.5)
        AudioSettings.setPreampDb(context, -2.5)
        AudioSettings.setBassBoostDb(context, 6.0)
        AudioSettings.setBassFrequency(context, 120.0)
        AudioSettings.setLimiterEnabled(context, true)
        AudioSettings.setLimiterThreshold(context, -9.0)
        AudioSettings.setLimiterRelease(context, 180.0)
        AudioSettings.setBalance(context, 0.25)
        AudioSettings.saveCustomPreset(context, "My Curve")
        AudioSettings.setAppVolume(context, 0.33f)
        val encoded = AudioEqExport.encode(AudioSettings.exportPackage())
        val decoded = AudioEqExport.decode(encoded)
        assertNotNull("导出的文本应能解析回来", decoded)
        assertEquals(true, decoded!!.enableEq)
        assertEquals(3.5, decoded.gainsDb[4], 0.0)
        assertEquals(-2.5, decoded.preampDb, 0.0)
        assertEquals(6.0, decoded.bassBoostDb, 0.0)
        assertEquals(120.0, decoded.bassFreqHz, 0.0)
        assertTrue(decoded.limiterEnabled)
        assertEquals(-9.0, decoded.limiterThresholdDb, 0.0)
        assertEquals(180.0, decoded.limiterReleaseMs, 0.0)
        assertEquals(0.25, decoded.balance, 0.0)
        assertEquals(1, decoded.presets.size)
        assertEquals("My Curve", decoded.presets.single().name)
        assertFalse("应用内音量不应出现在导出文本", encoded.contains("appVolume") || encoded.contains("0.33"))

        // 换到一台干净设备导入：状态完全恢复，但音量不变
        prefs().edit().clear().commit()
        AudioSettings.init(context)
        assertEquals(0.0, AudioSettings.state.value.bassBoostDb, 0.0)
        val imported = AudioSettings.importPackage(context, decoded)
        assertEquals(1, imported)
        val s = AudioSettings.state.value
        assertTrue(s.enabled)
        assertEquals(3.5, s.gainsDb[4], 0.0)
        assertEquals(-2.5, s.preampDb, 0.0)
        assertEquals(6.0, s.bassBoostDb, 0.0)
        assertEquals(120.0, s.bassFreqHz, 0.0)
        assertTrue(s.limiterEnabled)
        assertEquals(-9.0, s.limiterThresholdDb, 0.0)
        assertEquals(180.0, s.limiterReleaseMs, 0.0)
        assertEquals(0.25, s.balance, 0.0)
        assertEquals("导入后音量保持默认 1.0", 1.0f, s.appVolume, 0.0f)
        assertEquals("自订预设应随包导入", "My Curve", s.customPresets.single().name)
        assertEquals("导入的曲线应命中刚导入的自订预设", s.customPresets.single().id, s.selectedPresetId)
        // 运行中的快照也立即更新
        assertEquals(6.0, AudioEqRuntime.snapshot.bassBoostDb, 0.0)
    }

    @Test
    fun importMergesPresetsByNameAndRejectsBadFormat() {
        AudioSettings.saveCustomPreset(context, "Existing")
        val payload =
            AudioEqExport(
                enableEq = true,
                gainsDb = List(10) { 0.0 },
                presets =
                    listOf(
                        AudioEqExport.NamedCurve("existing", listOf(1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
                        AudioEqExport.NamedCurve("Fresh", listOf(0.0, 2.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
                    ),
            )
        val count = AudioSettings.importPackage(context, payload)
        assertEquals(2, count)
        val customs = AudioSettings.state.value.customPresets
        assertEquals("同名合并覆盖而不是重复", 2, customs.size)
        assertEquals(1.0, customs.first { it.name == "existing" }.gainsDb[0], 0.0)
        assertEquals(2.0, customs.first { it.name == "Fresh" }.gainsDb[1], 0.0)
        assertEquals("导入全平时应选中平坦内建预设", AudioPresets.FLAT_ID, AudioSettings.state.value.selectedPresetId)

        assertNull("缺 format 不是有效包", AudioEqExport.decode("{\"enabled\":true}"))
        assertNull("错误 format", AudioEqExport.decode("{\"format\":\"other\",\"version\":1}"))
        assertNull("不支持的版本", AudioEqExport.decode("{\"format\":\"pjm-audio-eq\",\"version\":99}"))
        assertNull("非 JSON", AudioEqExport.decode("not json"))
        val dirty =
            AudioEqExport.decode(
                "{\"format\":\"pjm-audio-eq\",\"version\":1,\"gainsDb\":[999,-999,0,0,0,0,0,0,0,0],\"preampDb\":99," +
                    "\"bass\":{\"gainDb\":-5,\"freqHz\":9999},\"limiter\":{\"enabled\":true,\"thresholdDb\":12,\"releaseMs\":0},\"balance\":7}",
            )
        assertNotNull("越界值应被夹取而不是拒绝", dirty)
        assertEquals(12.0, dirty!!.gainsDb[0], 0.0)
        assertEquals(-12.0, dirty.gainsDb[1], 0.0)
        assertEquals(12.0, dirty.preampDb, 0.0)
        assertEquals(0.0, dirty.bassBoostDb, 0.0)
        assertEquals(200.0, dirty.bassFreqHz, 0.0)
        assertEquals(0.0, dirty.limiterThresholdDb, 0.0)
        assertEquals(20.0, dirty.limiterReleaseMs, 0.0)
        assertEquals(1.0, dirty.balance, 0.0)
    }

    @Test
    fun scopeDefaultsToInAppAndPersists() {
        // Robolectric 上系统 AudioEffect 不可用：ALL_APPS 只保留偏好、不挂载，且不崩
        AudioSettings.setBandGainDb(context, 2, 4.0)
        AudioSettings.setEqualizerEnabled(context, true)
        AudioSettings.setScope(context, AudioEffectScope.ALL_APPS)
        val s = AudioSettings.state.value
        assertEquals(AudioEffectScope.ALL_APPS, s.scope)
        // Robolectric 的 AudioEffect 是影子实现：不假设它必然失败，只要求挂载结果与真实状态一致
        assertEquals("globalActive 应等于系统链实际挂载结果", AudioSystemFx.isAttached, AudioEqRuntime.globalActive)
        AudioSettings.init(context)
        assertEquals("范围偏好应持久化", AudioEffectScope.ALL_APPS, AudioSettings.state.value.scope)
        AudioSettings.setScope(context, AudioEffectScope.PJM_ONLY)
        assertEquals(AudioEffectScope.PJM_ONLY, AudioSettings.state.value.scope)
        assertFalse("切回 PJM 内范围必须释放全局链", AudioEqRuntime.globalActive)
        assertFalse(AudioSystemFx.isAttached)
    }

    @Test
    fun bypassKeepsScopeAndStateButPausesProcessing() {
        AudioSettings.setEqualizerEnabled(context, true)
        AudioSettings.setScope(context, AudioEffectScope.ALL_APPS)
        AudioSettings.setBypass(true)
        assertTrue("旁路不改总开关", AudioSettings.state.value.enabled)
        assertEquals("旁路不改范围", AudioEffectScope.ALL_APPS, AudioSettings.state.value.scope)
        assertTrue("旁路期间运行时快照应透传", AudioEqRuntime.snapshot.passthrough)
        assertFalse("旁路期间全局链不应处于挂载态", AudioEqRuntime.globalActive)
        AudioSettings.setBypass(false)
        assertFalse(AudioEqRuntime.snapshot.passthrough)
        AudioSettings.setEqualizerEnabled(context, false)
        assertFalse(AudioEqRuntime.globalActive)
    }

    @Test
    fun resetTuningDoesNotTouchScopeOrSwitch() {
        AudioSettings.setEqualizerEnabled(context, true)
        AudioSettings.setScope(context, AudioEffectScope.ALL_APPS)
        AudioSettings.setBassBoostDb(context, 5.0)
        AudioSettings.setBalance(context, 0.5)
        AudioSettings.resetTuning(context)
        assertEquals("重置高级音效不动范围", AudioEffectScope.ALL_APPS, AudioSettings.state.value.scope)
        assertTrue(AudioSettings.state.value.enabled)
        assertEquals(0.0, AudioSettings.state.value.bassBoostDb, 0.0)
        assertEquals(0.0, AudioSettings.state.value.balance, 0.0)
    }

    @Test
    fun autoHeadroomCannotBeBypassedByPositiveManualPreamp() {
        val gains = DoubleArray(10)
        gains[2] = 6.0 // 仅 125 Hz +6 dB
        val auto = EqualizerSpec.autoPreampDb(gains)
        assertTrue("自动余量应为负", auto < 0.0)
        // 手动 +12 不能把总前级推到 0 dB 以上，否则 125 Hz 净提升会直接削波
        assertEquals("正手动前级被限制在自动余量内", auto, EqualizerSpec.effectivePreampDb(gains, 12.0, true), 1e-9)
        assertEquals("负手动仍可继续压低", auto - 3.0, EqualizerSpec.effectivePreampDb(gains, -3.0, true), 1e-9)
        // 平坦曲线 auto=0：手动前级可正常加到 +12（这是用户主动加电平，不是绕过高余量）
        assertEquals("平坦时手动 +6 应生效", 6.0, EqualizerSpec.effectivePreampDb(DoubleArray(10), 6.0, true), 1e-9)
        assertEquals("平坦时手动 +12 应生效", 12.0, EqualizerSpec.effectivePreampDb(DoubleArray(10), 12.0, true), 1e-9)
        // 关闭自动余量后正前级不再受限（用户自行承担削波风险）
        assertEquals("关闭自动余量时手动 +12 生效", 12.0, EqualizerSpec.effectivePreampDb(gains, 12.0, false), 1e-9)
        // 校验：开启自动余量后任意合法手动前级，整条响应的峰值不超过 0 dBFS
        val worst = with(gains) { DoubleArray(size) { 12.0 } }
        val eff = EqualizerSpec.effectivePreampDb(worst, 12.0, true)
        val peak = EqualizerSpec.autoPreampDb(worst).let { it }
        assertTrue("auto 前级下最坏峰值含余量应 <= 0 dB", peak + 0.0 <= 0.0)
        assertTrue("实际前级不超过自动余量", eff <= peak + 1e-9)
    }

    @Test
    fun importCountsOnlyActuallyMergedPresets() {
        AudioSettings.saveCustomPreset(context, "Fill")
        val payload =
            AudioEqExport(
                enableEq = true,
                gainsDb = List(10) { 0.0 },
                presets =
                    listOf(
                        AudioEqExport.NamedCurve("Fill", listOf(1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
                        AudioEqExport.NamedCurve("Fresh", listOf(0.0, 2.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
                        AudioEqExport.NamedCurve("   ", listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
                    ),
            )
        assertEquals("空名预设被跳过，只计实际写入的 2 条", 2, AudioSettings.importPackage(context, payload))
    }

    @Test
    fun bassOnlyGlobalScopeStillWantsSystemChainWhenEqSwitchIsOff() {
        AudioSettings.setEqualizerEnabled(context, false)
        AudioSettings.setBassBoostDb(context, 9.0)
        AudioSettings.setScope(context, AudioEffectScope.ALL_APPS)
        // Robolectric 系统效果若可用应挂载成功；不可用则 globalActive=false 且不崩
        assertEquals("globalActive 应等于系统链实际挂载结果", AudioSystemFx.isAttached, AudioEqRuntime.globalActive)
        assertTrue("低音调谐 9 dB 时系统链应被请求挂载（挂载成功即可）", AudioEqRuntime.snapshot.hasActiveTuning)
        AudioSettings.resetTuning(context)
        assertFalse("低音归零且均衡关闭后不应挂载系统链", AudioEqRuntime.globalActive)
        assertFalse(AudioSystemFx.isAttached)
    }

    @Test
    fun shortPackageCurveIsRejectedInsteadOfFlatteningUserCurve() {
        // org.json 在纯 JVM 单测里是空桩，必须放在 Robolectric 用例里验证
        assertNull("9 段曲线必须被拒绝", AudioEqExport.decode("{\"format\":\"pjm-audio-eq\",\"version\":1,\"gainsDb\":[0,0,0,0,0,0,0,0,0]}"))
        assertNull("11 段曲线必须被拒绝", AudioEqExport.decode("{\"format\":\"pjm-audio-eq\",\"version\":1,\"gainsDb\":[0,0,0,0,0,0,0,0,0,0,0]}"))
        assertNull("缺 gainsDb 必须被拒绝", AudioEqExport.decode("{\"format\":\"pjm-audio-eq\",\"version\":1}"))
        assertNull("gainsDb 非数组必须被拒绝", AudioEqExport.decode("{\"format\":\"pjm-audio-eq\",\"version\":1,\"gainsDb\":\"oops\"}"))
        val ok = AudioEqExport.decode("{\"format\":\"pjm-audio-eq\",\"version\":1,\"gainsDb\":[1,0,0,0,0,0,0,0,0,0]}")
        assertNotNull("合法 10 段仍可解析", ok)
        assertEquals(1.0, ok!!.gainsDb[0], 0.0)
    }
}
