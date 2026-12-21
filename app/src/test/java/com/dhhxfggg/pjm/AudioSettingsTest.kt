package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.audio.AudioEqRuntime
import com.dhhxfggg.pjm.domain.audio.AudioPresets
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
}
