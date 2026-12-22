package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.audio.AudioPresets
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.ui.screen.equalizerPresetMenuItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 预设菜单数据的纯逻辑：内建与自订合成一份有序列表、选中态正确、名称口径与持久化一致。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EqualizerPresetMenuTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun labels() = AudioPresets.BUILTINS.associate { it.id to "label_${it.id}" }

    @Before
    fun clean() {
        context
            .getSharedPreferences("pjm_audio", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        AudioSettings.init(context)
    }

    @Test
    fun builtinsComeFirstAndCustomPresetsFollowInOrder() {
        AudioSettings.saveCustomPreset(context, "我的低音", listOf(4.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        AudioSettings.saveCustomPreset(context, "我的高音", listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 5.0, 5.0))
        val items = equalizerPresetMenuItems(AudioSettings.state.value, labels())
        assertEquals(AudioPresets.BUILTINS.size + 2, items.size)
        assertTrue(items.take(AudioPresets.BUILTINS.size).all { it.preset.builtin })
        assertEquals("我的低音", items[AudioPresets.BUILTINS.size].label)
        assertEquals("我的高音", items[AudioPresets.BUILTINS.size + 1].label)
    }

    @Test
    fun selectedPresetIsMarkedAndDraftHasNoSelection() {
        AudioSettings.selectPreset(context, AudioPresets.find("builtin_rock")!!)
        var items = equalizerPresetMenuItems(AudioSettings.state.value, labels())
        assertEquals(1, items.count { it.selected })
        assertEquals("builtin_rock", items.first { it.selected }.id)
        assertEquals("label_builtin_rock", items.first { it.selected }.label)
        AudioSettings.setBandGainDb(context, 0, 3.0)
        items = equalizerPresetMenuItems(AudioSettings.state.value, labels())
        assertFalse("自订草稿下没有预设被选中", items.any { it.selected })
    }

    @Test
    fun customPresetNameIsUsedVerbatimWhileBuiltinUsesLabelMap() {
        AudioSettings.saveCustomPreset(context, "深夜人声", AudioPresets.find("builtin_vocal")!!.gainsDb)
        AudioSettings.selectPreset(
            context,
            AudioSettings.state.value.customPresets
                .first(),
        )
        val items = equalizerPresetMenuItems(AudioSettings.state.value, labels())
        assertEquals("深夜人声", items.first { it.selected }.label)
    }
}
