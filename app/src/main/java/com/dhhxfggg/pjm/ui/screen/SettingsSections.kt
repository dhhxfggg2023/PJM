package com.dhhxfggg.pjm.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.shizuku.EmbeddedPrivilegedIo
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmSlider
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.navigation.NavTab
import com.dhhxfggg.pjm.ui.navigation.NavTabPolicy
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetAmber
import com.dhhxfggg.pjm.ui.theme.PresetBiliPink
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue
import com.dhhxfggg.pjm.ui.theme.PresetForest
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.PresetRose
import com.dhhxfggg.pjm.ui.theme.PresetSage
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 閫掑綊姹傜洰褰曟€诲ぇ灏忥紝鐢ㄤ簬璇婃柇椤垫樉绀虹紦瀛樹笌鏃ュ織鍗犵敤銆?
 *
 * @return 绱瀛楄妭鏁帮紝鐩綍涓嶅彲璇绘椂涓?0
 */
private fun dirSizeBytes(dir: File?): Long = dir?.listFiles()?.sumOf { if (it.isFile) it.length() else dirSizeBytes(it) } ?: 0L

/**
 * 鍧囪　鍣ㄩ潰鏉匡細5 鏍圭旱鍚戞帹瀛愩€?
 * 鐙珛鎴愰潰鏉胯€屼笉鏄杩涜缃垪琛紝鏄负浜嗚鎺ㄥ瓙鐙韩鎵嬪娍锛屾嫋鍔ㄦ椂涓嶄細琚〉闈㈡粴鍔ㄦ姠璧般€?
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EqualizerPanel(
    gains: MutableList<Float>,
    onDismiss: () -> Unit,
    onCommit: (Int, Float) -> Unit,
    onReset: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.eq_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                // 涓€閿妸 5 娈垫帹瀛愬綊闆讹紙卤0 dB锛夛紝鐪佸幓涓€娈垫鎷栧洖鍘?
                TextActionButton(text = stringResource(R.string.eq_reset), onClick = onReset)
            }
            // 鎺ㄥ瓙闀垮害璺熼殢鍙敤绌洪棿锛氱珫鍚戞帹瀛愬お鐭氨娌℃硶寰皟锛屽洜姝や繚搴?200dp
            BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                // 闈㈡澘鏁翠綋鍗犲睆绾?0.6锛屾帹瀛愬彧鍗犲叾涓竴娈碉細澶珮鍙嶈€屼笉鏂逛究鎷囨寚澶熷埌椤?
                val travel = (maxHeight * 0.45f).coerceIn(200.dp, 300.dp)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AudioSettings.BAND_FREQS.indices.forEach { index ->
                        // 姣忔绛夊垎鍒楀锛涙帹瀛愯嚜宸?fillMaxWidth 鎾戞弧鍒楀銆?
                        // 涓嶇敤銆屾í鍚戝害閲?+ rotate(-90掳)銆嶆憜鎴愮珫鍚戯細鏃嬭浆鍙敼缁樺埗锛屽竷灞€灏哄涓庣偣鍑诲懡涓尯
                        // 浠嶇暀鍦ㄦí鍚戜笂锛岀獎瀹瑰櫒閲岃繕寰楅潬 requiredWidth 缁曞紑鐖剁害鏉燂紝缁撴灉鏄建閬撶敾寰楁瘮瀹瑰櫒闀裤€?
                        // 鎵嬫寚鎸変笅鍘诲懡涓殑鍗存槸鍒殑浣嶇疆銆傜洿鎺ョ粰涓€鏍圭珫鍚戞帹瀛愶紝涓夎€呮墠鑳戒竴鑷淬€?
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = (if (gains[index] >= 0f) "+" else "") + gains[index].toInt().toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            PjmSlider(
                                value = gains[index],
                                valueRange = -12f..12f,
                                onValueChange = { gains[index] = it },
                                onValueChangeFinished = { onCommit(index, gains[index]) },
                                vertical = true,
                                // 楂樺害鐢卞竷灞€缁欙紙travel锛夛紝瀹藉害濉弧鏈垪 鈥斺€?鐪熸鐨勭旱鍚戞帹瀛愶紝
                                // 鎷栧姩鏂瑰悜銆佽建閬撻暱搴︺€佸懡涓尯涓夎€呬竴鑷?
                                modifier = Modifier.fillMaxWidth().height(travel),
                            )
                            Text(
                                text = AudioSettings.BAND_LABELS[index],
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Text(
                text = stringResource(R.string.eq_band_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
internal fun MainCategoryList(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
    managedAppCount: Int,
    /** AI 閰嶇疆鎽樿锛堟湭閰嶇疆鏃朵负 null锛夛紱鐢辫皟鐢ㄦ柟璇诲疄闄呴厤缃紶杩涙潵 */
    aiSummary: String? = null,
    onNavigate: (SettingsPage) -> Unit,
    // 澶囦唤宸插畨瑁呭簲鐢ㄨ蛋鐙珛璺敱锛堣嚜宸卞甫鎼滅储妗嗗拰鏁村睆鍒楄〃锛夛紝鎵€浠ユ槸鍥炶皟鑰屼笉鏄簩绾ч〉闈?
    onOpenAppBackup: () -> Unit = {},
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // ============================================================
        // 灞傜骇瑙勫垝锛堟湰杞噸鎺掞級
        //
        // 涓婁竴鐗堟槸銆岄€氱敤 / 鍐呭涓庡鍏?/ 鏁版嵁涓庣淮鎶ゃ€嶄笁缁勩€佹瘡椤瑰钩绛夛紝
        // 浜庢槸 **AI 鍔╂墜**鍜屻€屽瑙傘€嶃€岄煶棰戞挱鏀俱€嶅苟鍒楀湪銆岄€氱敤銆嶇殑绗?5 浣?鈥斺€?
        // 涓€涓甫 11 涓ā鍨嬨€佸伐鍏疯皟鐢ㄣ€佹巿鏉冭寖鍥淬€佷汉鏍艰鍒欍€佸瀹舵湇鍔℃。妗堢殑瀛愮郴缁燂紝
        // 鍏ュ彛灞傜骇鍜屻€屾崲涓富棰樸€嶄竴鏍枫€傝繖鏄€孉I 涓嶅儚涓ぇ鍔熻兘銆嶆渶鐩存帴鐨勫師鍥犮€?
        //
        // 鐜板湪鎸?*鐢ㄦ埛蹇冩櫤**鑰屼笉鏄寜浠ｇ爜妯″潡鍒嗙粍锛?
        //
        //  1. 銆怉I銆戔€斺€?鍗曠嫭鎴愮粍鏀炬渶涓婇潰銆傚畠鏄綋鍓嶇殑鏃楄埌鍔熻兘锛?
        //     鑰屼笖鏄渶闇€瑕併€岄厤涓€娆°€佷箣鍚庣粡甯歌皟銆嶇殑涓滆タ銆?
        //  2. 銆愰€氱敤銆戔€斺€?澶栬銆侀煶棰戙€佹帴绠°€佷紶杈擄細鏀瑰彉搴旂敤**鎬庝箞鐢?*銆?
        //  3. 銆愬唴瀹逛笌瀵煎叆銆戔€斺€?鏂囦欢鎬庝箞杩涘簱銆?
        //  4. 銆愭暟鎹笌缁存姢銆戔€斺€?鍑洪棶棰樻椂鎵嶆潵銆?
        //
        // 椤哄簭鍗抽噸瑕佹€э紝浠庝笂鍒颁笅灏辨槸銆屾棩甯?鈫?鍋跺皵 鈫?鍑洪棶棰樸€嶃€?
        // ============================================================

        // ---- 1. AI ----
        SettingsCategory(title = stringResource(R.string.settings_group_ai)) {
            SettingsButton(
                icon = Lucide.Bot,
                title = stringResource(R.string.settings_title_ai),
                description =
                    aiSummary?.let {
                        stringResource(R.string.settings_desc_ai_configured, it)
                    } ?: stringResource(R.string.settings_desc_ai_not_configured),
                onClick = { onNavigate(SettingsPage.Ai) },
                accent = PresetLavender,
            )
        }

        // ---- 2. 閫氱敤锛氭敼鍙樺簲鐢ㄦ€庝箞鐢?----
        SettingsCategory(title = stringResource(R.string.settings_group_general)) {
            SettingsButton(
                icon = Lucide.Palette,
                title = stringResource(R.string.settings_title_appearance),
                description =
                    stringResource(
                        R.string.settings_desc_appearance_summary,
                        settings.theme,
                        "%.2f".format(settings.globalUiScale),
                    ),
                onClick = { onNavigate(SettingsPage.Appearance) },
                accent = PresetLavender,
            )
            SettingsButton(
                icon = Lucide.Speaker,
                title = stringResource(R.string.settings_title_audio_playback),
                description = stringResource(R.string.settings_desc_audio_playback),
                onClick = { onNavigate(SettingsPage.Audio) },
                accent = PresetRose,
            )
            SettingsButton(
                icon = Lucide.Smartphone,
                title = stringResource(R.string.settings_title_app_takeover),
                description =
                    if (managedAppCount > 0) {
                        stringResource(R.string.settings_desc_app_takeover_summary, managedAppCount)
                    } else {
                        stringResource(R.string.settings_desc_app_takeover_off)
                    },
                onClick = { onNavigate(SettingsPage.AppsTakeover) },
                accent = PresetDustyBlue,
            )
            SettingsButton(
                icon = Lucide.MonitorSmartphone,
                title = stringResource(R.string.settings_title_transfer),
                description = stringResource(R.string.settings_desc_transfer),
                onClick = { onNavigate(SettingsPage.Transfer) },
                accent = PresetForest,
            )
            // 銆屽簳閮ㄥ鑸€嶏細鍏虫帀涓嶇敤鐨勯〉绛俱€傛斁鍦ㄣ€岄€氱敤銆嶆渶鍚庝竴鏍?鈥斺€?
            // 瀹冩敼鐨勬槸搴旂敤澶栧３锛屽拰涓婇潰鍥涢」锛堝瑙?闊抽/鎺ョ/浼犺緭锛夊睘浜庡悓涓€灞傘€?
            SettingsButton(
                icon = Lucide.LayoutGrid,
                title = stringResource(R.string.settings_title_bottom_tabs),
                description = stringResource(R.string.settings_desc_bottom_tabs_summary),
                onClick = { onNavigate(SettingsPage.BottomTabs) },
                accent = PresetDustyBlue,
            )
        }
        // 銆屽唴瀹逛笌瀵煎叆銆嶏細鍐冲畾鏂囦欢鎬庝箞杩涘簱
        SettingsCategory(title = stringResource(R.string.settings_group_content)) {
            SettingsButton(
                icon = Lucide.Database,
                title = stringResource(R.string.settings_title_auto_ingest),
                description =
                    stringResource(
                        R.string.settings_desc_auto_delete_grid,
                        if (settings.autoDeleteOriginal) stringResource(R.string.toggle_on) else stringResource(R.string.toggle_off),
                        settings.gridSpanCount,
                    ),
                onClick = { onNavigate(SettingsPage.Ingestion) },
                accent = PresetForest,
            )
            SettingsButton(
                icon = Lucide.MonitorPlay,
                title = stringResource(R.string.settings_title_bili_scan_strategy),
                description =
                    stringResource(
                        R.string.settings_desc_bili_auto_delete_summary,
                        if (settings.biliAutoDelete) stringResource(R.string.toggle_on) else stringResource(R.string.toggle_off),
                    ),
                onClick = { onNavigate(SettingsPage.Bilibili) },
                accent = PresetBiliPink,
            )
            SettingsButton(
                icon = Lucide.Play,
                title = stringResource(R.string.settings_title_discovery),
                description = stringResource(R.string.settings_desc_discovery),
                onClick = { onNavigate(SettingsPage.Discovery) },
                accent = PresetLavender,
            )
            // 澶囦唤宸插畨瑁呭簲鐢細浜х墿钀藉湪銆屽叾浠栥€嶅垎绫伙紝涓庛€屾枃浠舵€庝箞杩涘簱銆嶅悓缁勬渶瀹规槗鎵惧埌
            SettingsButton(
                icon = Lucide.Package,
                title = stringResource(R.string.app_backup_settings_title),
                description = stringResource(R.string.app_backup_settings_desc),
                onClick = onOpenAppBackup,
                accent = PresetSage,
            )
        }
        // 銆屾暟鎹笌缁存姢銆嶏細璇婃柇銆佹竻鐞嗐€佹牎楠?
        SettingsCategory(title = stringResource(R.string.settings_group_data)) {
            SettingsButton(
                icon = Lucide.Wrench,
                title = stringResource(R.string.settings_title_diag_maintenance),
                description = stringResource(R.string.settings_desc_diag_maintenance),
                onClick = { onNavigate(SettingsPage.Maintenance) },
                accent = PresetAmber,
            )
        }
        // 鍒楄〃閾哄埌灞忓箷搴曢儴锛堝簳鏍忛€忔槑锛夛紝鏈熬琛ュ嚭搴曟爮楂樺害锛?
        // 淇濊瘉銆岀郴缁熻瘖鏂笌缁存姢銆嶈繖绫绘渶鍚庝竴椤硅兘瀹屾暣婊氬嚭鏉ュ苟鐐瑰埌
        Spacer(Modifier.height(24.dp))
        SettingsBottomSpacer()
    }
}

/**
 * 闊抽鎾斁璁剧疆锛? 娈靛潎琛″櫒涓庡簲鐢ㄥ唴闊抽噺銆?
 * 涓よ€呴兘鍏ㄥ眬鐢熸晥锛屽悗鍙版挱鏀惧悓鏍疯蛋杩欏閰嶇疆銆?
 */
@Composable
internal fun AudioPlaybackSettings() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(AudioSettings.isEqualizerEnabled(context)) }
    var volume by remember { mutableFloatStateOf(AudioSettings.appVolume(context)) }
    val gains =
        remember {
            mutableStateListOf<Float>().apply {
                AudioSettings.BAND_FREQS.indices.forEach { add(AudioSettings.bandGainDb(context, it)) }
            }
        }
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_audio)) {
            SettingsSwitch(
                icon = Lucide.SlidersHorizontal,
                title = stringResource(R.string.audio_eq_enabled),
                description = stringResource(R.string.audio_eq_hint),
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    AudioSettings.setEqualizerEnabled(context, it)
                },
                accent = PresetLavender,
            )
            // 鍧囪　鍣ㄦ斁鍦ㄧ嫭绔嬮潰鏉块噷鐢ㄧ旱鍚戞帹瀛愶細鍒楄〃閲岀殑妯悜婊戝潡鍦ㄦ粴鍔ㄦ椂寰堝鏄撹璇Е锛?
            // 闈㈡澘鍐呮病鏈夋粴鍔紝鍚勬帹瀛愪簰涓嶅共鎵般€?
            var showEqPanel by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                        AudioSettings.BAND_LABELS.indices.joinToString("  ") { index ->
                            AudioSettings.BAND_LABELS[index] + " " + gains[index].toInt().toString()
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextActionButton(text = stringResource(R.string.eq_adjust), onClick = { showEqPanel = true })
            }
            if (showEqPanel) {
                EqualizerPanel(
                    gains = gains,
                    onDismiss = { showEqPanel = false },
                    onCommit = { index, value -> AudioSettings.setBandGainDb(context, index, value) },
                    onReset = {
                        for (index in gains.indices) {
                            gains[index] = 0f
                            AudioSettings.setBandGainDb(context, index, 0f)
                        }
                    },
                )
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_volume)) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Text(
                    text = stringResource(R.string.audio_app_volume) + "  " + (volume * 100).toInt() + "%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PjmSlider(
                    value = volume,
                    valueRange = 0f..1f,
                    onValueChange = { volume = it },
                    onValueChangeFinished = { AudioSettings.setAppVolume(context, volume) },
                )
            }
        }
        SettingsBottomSpacer()
    }
}

/**
 * 搴曢儴瀵艰埅璁剧疆锛氬簳鏍忔樉绀哄摢鍑犱釜椤电銆?
 *
 * ### 涓轰粈涔堝崟鐙垚椤?
 * 杩欐鎺у埗鐨勬槸**鏁存潯搴曟爮**锛岃法鎵€鏈夐〉闈㈢敓鏁堬紝涓嶆槸浠讳綍鍗曚竴椤甸潰鐨勫亸濂姐€?
 * 涓婁竴鐗堟妸瀹冨杩涖€屽彂鐜伴〉銆嶈缃噷锛屼簬鏄嚭鐜颁竴涓緢濂囨€殑鐜拌薄锛?
 * 鐢ㄦ埛鎯虫敹璧枫€岃亰澶┿€嶉〉锛屽緱鍏堢偣杩涖€屽彂鐜伴〉銆嶁€斺€?
 * 鍔熻兘瀛樺湪浣嗘病浜烘壘寰楀埌锛岀瓑浜庝笉瀛樺湪銆?
 *
 * ### 鍏虫帀涔嬪悗杩樿兘鍥炴潵锛堝彲閫嗭級
 * 寮€鍏虫槸**鍙屽悜**鐨勶細鍏虫帀 鈫?搴曟爮灏戜竴椤癸紱鎵撳紑 鈫?绔嬪埢鍥炴潵銆?
 * 涓婚〉涓庤缃〉鐢?[NavTabPolicy.PINNED] 閽夋涓嶅彲鍏?鈥斺€?
 * 杩欎竴椤靛氨鏄€屾敼鍥炴潵銆嶇殑鍞竴鍏ュ彛锛屾妸鍏ュ彛鏈韩鍏虫帀浼氭妸浜洪攣姝汇€?
 * 鐢ㄦ埛姝ｅ仠鍦ㄨ鍏虫帀鐨勯偅涓€椤垫椂锛孾NavTabPolicy.fallbackRoute] 浼氭妸浠栭€佸洖涓婚〉锛?
 * 涓嶄細鍑虹幇銆屽簳鏍忔病鏈夊畠銆佽繑鍥為敭涔熼€€涓嶅嚭鍘汇€嶇殑瀛ゅ矝銆?
 */
@Composable
internal fun BottomTabsSettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_bottom_tabs)) {
            Text(
                text = stringResource(R.string.settings_desc_bottom_tabs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = 6.dp),
            )
            NavTab.entries
                .filter { it !in NavTabPolicy.PINNED }
                .forEach { tab ->
                    val visible = tab.id !in settings.hiddenNavTabs
                    SettingsSwitch(
                        icon = if (tab == NavTab.DISCOVERY) Lucide.Compass else Lucide.LayoutGrid,
                        title = stringResource(tab.labelRes),
                        description = stringResource(R.string.settings_desc_tab_visible),
                        checked = visible,
                        onCheckedChange = { checked ->
                            // 鍏虫帀寮€鍏?= 鎶婅椤电鍔犺繘闅愯棌闆嗗悎锛涙墦寮€ = 绉婚櫎銆?
                            val next =
                                if (checked) {
                                    settings.hiddenNavTabs - tab.id
                                } else {
                                    settings.hiddenNavTabs + tab.id
                                }
                            settingsViewModel.updateSetting(Settings.KEY_HIDDEN_NAV_TABS, next)
                        },
                    )
                }
        }
        Spacer(Modifier.height(24.dp))
        SettingsBottomSpacer()
    }
}

/**
 * 鍙戠幇椤佃缃細榛樿鍒嗙被閫夋嫨锛堝浘鐗囥€佽棰戙€丅绔欒棰戙€侀煶棰戯級锛屼笌鍏跺畠璁剧疆椤逛繚鎸佸悓涓€濂楀眰绾с€?
 */
@Composable
internal fun DiscoverySettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
) {
    val options =
        listOf(
            "images" to R.string.cat_short_images,
            "videos" to R.string.cat_short_videos,
            "bili_videos" to R.string.cat_short_bili_videos,
            "audios" to R.string.cat_short_audios,
        )
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // 椤电鍙鎬ф湰鏉ユ斁鍦ㄨ繖涓€椤碉紝鐜板湪绉诲埌浜嗐€岄€氱敤 鈫?搴曢儴瀵艰埅銆嶃€?
        //
        // ### 涓轰粈涔堢Щ璧?
        // 杩欐鎺у埗鐨勬槸**鏁存潯搴曟爮鏄剧ず鍝嚑椤?*锛屼笉鏄€屽彂鐜伴〉鎬庝箞鐢ㄣ€嶃€?
        // 鎯虫敹璧枫€岃亰澶┿€嶉〉鐨勭敤鎴凤紝绗竴鍙嶅簲鏄幓閫氱敤/澶栬鎵撅紝缁濅笉浼氭兂鍒扮偣杩涖€屽彂鐜伴〉銆嶁€斺€?
        // 鍔熻兘瀛樺湪浣嗘壘涓嶅埌锛岀瓑浜庢病鏈夈€傜幇鍦ㄥ畠鏈変簡鐙珛鍏ュ彛锛堣 BottomTabsSettings锛夈€?
        SettingsCategory(title = stringResource(R.string.discovery_default_cat)) {
            Text(
                text = stringResource(R.string.discovery_default_cat_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                // 閫夐」鎸夊唴瀹瑰搴﹀眳涓帓甯冿紝涓嶇敤 weight(1f) 鎷夋弧瀹藉害锛岄伩鍏嶅張瀹藉張鎵?
                options.chunked(2).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        // 鍚屼竴琛屼袱涓€夐」瀹藉害瀵瑰崐鍒嗭細鍥涗釜鎸夐挳澶у皬涓€鑷达紝涓嶄細涓€涓涓€涓獎
                        row.forEach { (value, labelRes) ->
                            PjmChip(
                                selected = settings.discoveryDefaultMode == value,
                                onClick = { settingsViewModel.updateSetting(Settings.KEY_DISCOVERY_DEFAULT_MODE, value) },
                                label = stringResource(labelRes),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
        SettingsCategory(title = stringResource(R.string.discovery_random_rules)) {
            Text(
                text = stringResource(R.string.discovery_random_rules_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        SettingsBottomSpacer()
    }
}

@Composable
internal fun AppearanceSettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
    onSelectBg: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_interaction)) {
            SettingsSwitch(
                icon = Lucide.ArrowLeft,
                title = stringResource(R.string.settings_title_predictive_back),
                description = stringResource(R.string.settings_desc_predictive_back),
                checked = settings.predictiveBackEnabled,
                onCheckedChange = { settingsViewModel.updateSetting(Settings.KEY_PREDICTIVE_BACK, it) },
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_theme_colors)) {
            SettingsOptionLabel(stringResource(R.string.settings_label_theme))
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(
                    "system" to stringResource(R.string.theme_system),
                    "light" to stringResource(R.string.theme_light),
                    "dark" to stringResource(R.string.theme_dark),
                ).forEach { (key, label) ->
                    PjmChip(
                        selected = settings.theme == key,
                        onClick = { settingsViewModel.updateSetting(Settings.KEY_THEME, key) },
                        label = label,
                    )
                }
            }
            // Android 12+ 澹佺焊鍔ㄦ€佸彇鑹插紑鍏筹細鍏抽棴鍚庝娇鐢ㄥ唴缃捣娲嬭摑鑾叞杩厤鑹?
            SettingsSwitch(
                icon = Lucide.Palette,
                title = stringResource(R.string.settings_title_dynamic_color),
                description = stringResource(R.string.settings_desc_dynamic_color),
                checked = settings.isDynamicColorEnabled,
                onCheckedChange = { settingsViewModel.updateSetting(Settings.KEY_DYNAMIC_COLOR, it) },
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_frosted_background)) {
            SettingsSwitch(
                icon = Lucide.Image,
                title =
                    stringResource(
                        R.string.settings_title_custom_bg,
                    ),
                checked = settings.isCustomBackgroundEnabled,
                onCheckedChange = {
                    settingsViewModel.updateSetting(Settings.KEY_CUSTOM_BACKGROUND_ENABLED, it)
                },
            )
            if (settings.isCustomBackgroundEnabled) {
                SettingsButton(
                    icon = Lucide.Images,
                    title = stringResource(R.string.settings_title_select_bg),
                    description = stringResource(R.string.settings_desc_select_bg),
                    onClick = onSelectBg,
                )
                SettingsStepper(
                    icon = Lucide.Contrast,
                    title =
                        stringResource(
                            R.string.settings_title_bg_opacity,
                        ),
                    value = settings.backgroundOpacity,
                    step = 0.05f,
                    onValueChange = {
                        settingsViewModel.updateSetting(Settings.KEY_BACKGROUND_OPACITY, it)
                    },
                )
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_canvas_scale)) {
            SettingsStepper(
                icon = Lucide.Maximize,
                title = stringResource(R.string.settings_title_ui_scale),
                value = settings.globalUiScale,
                valueRange =
                    0.8f..1.2f,
                step = 0.01f,
                onValueChange = { settingsViewModel.updateSetting(Settings.KEY_GLOBAL_UI_SCALE, it) },
            )
        }
        // 銆屽簱灏侀潰銆嶏細棣栭〉鍒嗙被鍗＄墖涓婁娇鐢ㄧ殑闅忔満灏侀潰鍥?
        SettingsCategory(title = stringResource(R.string.settings_cat_cabinet_cover)) {
            SettingsSwitch(
                icon = Lucide.Image,
                title = stringResource(R.string.settings_title_random_cover),
                description = stringResource(R.string.settings_desc_random_cover),
                checked = settings.coverEnabled,
                onCheckedChange = { settingsViewModel.updateSetting(Settings.KEY_COVER_ENABLED, it) },
            )
            if (settings.coverEnabled) {
                SettingsOptionLabel(stringResource(R.string.settings_label_cover_refresh))
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("daily" to R.string.cover_refresh_daily, "each" to R.string.cover_refresh_each).forEach { (key, labelRes) ->
                        PjmChip(
                            selected = settings.coverRefresh == key,
                            onClick = { settingsViewModel.updateSetting(Settings.KEY_COVER_REFRESH, key) },
                            label = stringResource(labelRes),
                        )
                    }
                }
            }
        }
        SettingsBottomSpacer()
    }
}

@Composable
internal fun IngestionSettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_view_config)) {
            SettingsOptionLabel(stringResource(R.string.settings_label_grid_columns))
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(1, 2, 3, 4, 6).forEach { count ->
                    PjmChip(
                        selected = settings.gridSpanCount == count,
                        onClick = {
                            settingsViewModel.updateSetting(Settings.KEY_GRID_SPAN_COUNT, count)
                        },
                        label = count.toString(),
                    )
                }
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_auto_rules)) {
            SettingsSwitch(
                icon = Lucide.Trash2,
                title =
                    stringResource(
                        R.string.setting_auto_delete_original,
                    ),
                description =
                    stringResource(
                        R.string.setting_auto_delete_original_desc,
                    ),
                checked = settings.autoDeleteOriginal,
                onCheckedChange = {
                    settingsViewModel.updateSetting(Settings.KEY_AUTO_DELETE_ORIGINAL, it)
                },
            )
            SettingsSwitch(
                icon = Lucide.FileUp,
                title =
                    stringResource(
                        R.string.settings_title_auto_extract,
                    ),
                description =
                    stringResource(
                        R.string.settings_desc_auto_extract,
                    ),
                checked = settings.isArchiveAutoExtractionEnabled,
                onCheckedChange = {
                    settingsViewModel.updateSetting(Settings.KEY_ARCHIVE_AUTO_EXTRACTION, it)
                },
            )

            // 瀵嗙爜璁板繂锛氬紑鍏崇姸鎬佸瓨鍦?SharedPreferences锛堜笌瀵嗙爜鏈綋鍚屼竴涓瓨鍌級锛?
            // 鐢ㄦ湰鍦扮姸鎬佸埛鏂帮紝鍥犱负瀹冧笉鍙備笌 Settings 鏁版嵁娴佺殑鏁翠綋搴忓垪鍖栥€?
            val composeContext = LocalContext.current
            var rememberPassword by remember { mutableStateOf(ArchivePasswordStore.isEnabled(composeContext)) }
            var savedCount by remember { mutableStateOf(ArchivePasswordStore.size(composeContext)) }
            SettingsSwitch(
                icon = Lucide.KeyRound,
                title = stringResource(R.string.settings_remember_archive_password),
                description =
                    if (rememberPassword) {
                        stringResource(R.string.settings_saved_password_count, savedCount)
                    } else {
                        stringResource(R.string.settings_remember_archive_password_desc)
                    },
                checked = rememberPassword,
                onCheckedChange = { enabled ->
                    rememberPassword = enabled
                    ArchivePasswordStore.setEnabled(composeContext, enabled)
                    savedCount = ArchivePasswordStore.size(composeContext)
                },
            )
            var showPasswordList by remember { mutableStateOf(false) }
            var showClearConfirm by remember { mutableStateOf(false) }
            // 鏂囨鍦ㄧ粍鍚堟湡鍙栧ソ锛歴tringResource 鍙兘鍦?@Composable 涓婁笅鏂囪皟鐢紝
            // 鏀捐繘 onClick 杩欑被鏅€?lambda 閲岀紪璇戞湡灏变細鎶ラ敊銆?
            val clearedMsg = stringResource(R.string.toast_saved_password_cleared)
            if (rememberPassword && savedCount > 0) {
                Row(modifier = Modifier.padding(start = 12.dp)) {
                    TextActionButton(
                        text = stringResource(R.string.settings_view_saved_password),
                        onClick = { showPasswordList = true },
                    )
                    // 清空全库密码走危险档（淡红底 + 红字）：与下面二次确认的实心红
                    // （DangerConfirmButton）形成强度递进，并排的两个文字按钮区分不出破坏性
                    DangerActionButton(
                        text = stringResource(R.string.settings_clear_saved_password),
                        onClick = {
                            // 娓呴櫎涓嶅彲鎾ら攢锛氬繀椤诲厛寮圭‘璁わ紝涓嶈兘涓€鐐瑰氨鎶规帀鍏ㄥ簱瀵嗙爜
                            showClearConfirm = true
                        },
                    )
                }
            }
            if (showClearConfirm) {
                PjmAeroDialog(
                    onDismissRequest = { showClearConfirm = false },
                    title = stringResource(R.string.dialog_title_clear_saved_password),
                    icon = { Icon(Lucide.Trash2, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    confirmButton = {
                        // 清掉全库密码不可撤销，确认按钮用实心红（DangerConfirmButton），
                        // 与入口的淡红（DangerActionButton）区分开
                        DangerConfirmButton(
                            text = stringResource(R.string.action_delete),
                            onClick = {
                                ArchivePasswordStore.clear(composeContext)
                                savedCount = 0
                                showClearConfirm = false
                                AppNoticeBus.success(title = clearedMsg)
                            },
                        )
                    },
                    dismissButton = {
                        TextActionButton(text = stringResource(R.string.action_cancel), onClick = { showClearConfirm = false })
                    },
                ) {
                    Text(
                        text = stringResource(R.string.dialog_msg_clear_saved_password, savedCount),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (showPasswordList) {
                SavedPasswordsDialog(
                    entries = ArchivePasswordStore.savedEntries(composeContext),
                    onDismiss = { showPasswordList = false },
                )
            }
        }
        SettingsBottomSpacer()
    }
}

/**
 * 宸蹭繚瀛樼殑瑙ｅ帇瀵嗙爜鍒楄〃銆?
 *
 * 鍙灞曠ず锛氬瘑鐮佹槑鏂囧彲瑙侊紙鏈満瀵嗛挜搴撹В瀵嗗悗鎵嶄細鍒拌繖閲岋級锛屼絾娌℃湁浠讳綍淇敼鍏ュ彛 鈥斺€?
 * 鏀瑰瘑鐮佹病鏈夋剰涔夛紙涓嬫鑷姩灏濊瘯鐨勪粛鏄帇缂╁寘鐪熸鐨勯偅涓€涓級锛岃璋冩暣鍙兘娓呴櫎鍚庨噸鏂扮Н绱€?
 */
@Composable
private fun SavedPasswordsDialog(
    entries: List<ArchivePasswordStore.SavedEntry>,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_saved_passwords),
        icon = { Icon(Lucide.KeyRound, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        confirmButton = {
            // 只读列表的关闭出口，没有任何实际动作 → 弱化档
            TextActionButton(text = stringResource(R.string.action_confirm), onClick = onDismiss)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
        ) {
            Text(
                text =
                    if (entries.isEmpty()) {
                        stringResource(R.string.dialog_msg_saved_passwords_empty)
                    } else {
                        stringResource(R.string.dialog_msg_saved_passwords)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            entries.forEach { entry ->
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text(
                        // 绛夊瀛椾綋锛氬瘑鐮佸父鍚槗娣峰瓧绗︼紙l/1銆丱/0锛夛紝姣斾緥瀛椾綋涓嬪涓嶉綈涔熺湅涓嶆竻
                        text = entry.password,
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            if (entry.usedAt > 0L) {
                                stringResource(
                                    R.string.dialog_saved_password_used_at,
                                    FileUtils.formatFileTime(entry.usedAt),
                                )
                            } else {
                                stringResource(R.string.dialog_saved_password_never_used)
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun BilibiliSettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
    onOpenPicker: () -> Unit,
    onOpenMergedPicker: () -> Unit,
) {
    val context = LocalContext.current
    var showPrivilegedAdbDialog by remember { mutableStateOf(false) }
    // 閿€姣?SAF 鎺堟潈鐨勪簩娆＄‘璁わ紙涓嶅彲閫嗘搷浣滃繀椤绘湁纭锛岃 #223锛?
    var showClearAuthConfirm by remember { mutableStateOf(false) }
    // 鏂囨鍦ㄧ粍鍚堟湡鍙栧ソ锛歀ocalContext.getString 璇诲嚭鐨勮祫婧愪笉浼氳窡闅忚瑷€涓庨厤缃彉鍖?
    // 锛坙int 鐨?LocalContextResources锛夛紝涓嬮潰鐨勫洖璋冪洿鎺ュ鐢ㄨ繖浜涘€笺€?
    val privilegedReadyMsg = stringResource(R.string.toast_privileged_ready_all)
    val privilegedNotRunningMsg = stringResource(R.string.toast_privileged_not_running)
    val authRecordsDestroyedMsg = stringResource(R.string.toast_auth_records_destroyed)
    val copiedMsg = stringResource(R.string.toast_copied_to_clipboard)

    // 妫€娴?PJM 鍐呯疆鐗规潈鏈嶅姟锛坰hell 韬唤锛夋槸鍚﹀湪绾裤€?
    // 杞鍙湪椤甸潰鍙锛圫TARTED锛夋椂杩涜锛歸hile(true) 鍦ㄧ灞忓悗浠嶄細姣?3 绉?ping 涓€娆＄壒鏉冭繘绋?
    // 涓旀病鏈夊仠姝㈣矾寰勶紝鏀圭敤 repeatOnLifecycle 鍚庯紝閫€鍒板悗鍙板嵆鍋滄銆?
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var privilegedReady by remember { mutableStateOf(false) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                privilegedReady = EmbeddedPrivilegedIo.isAvailable(context)
                delay(3000)
            }
        }
    }
    // 鐘舵€佸彉鍖栨椂鐢ㄦí骞呮彁绀猴紙灏辩华/鏈繍琛岋級锛屼笉鍋氭垚鎸夐挳
    var lastPrivilegedReady by remember { mutableStateOf(false) }
    LaunchedEffect(privilegedReady) {
        if (privilegedReady != lastPrivilegedReady) {
            lastPrivilegedReady = privilegedReady
            val msg = if (privilegedReady) privilegedReadyMsg else privilegedNotRunningMsg
            AppNoticeBus.info(title = msg)
        }
    }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_privileged_access)) {
            // 鐘舵€佸崱锛堥潪鎸夐挳锛屼粎灞曠ず锛? 妯箙鎻愮ず
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                colors =
                    CardDefaults.cardColors(
                        // 灏辩华 = 涓昏壊锛涙湭灏辩华 = 娣′腑鎬с€?
                        // 鏈氨缁?*涓嶇敤** surfaceVariant 鍏ㄦ祿搴︼細鏈〉鍏朵粬鍗＄墖閮芥槸
                        // 鍗婇€忔槑 surface锛?.82锛夛紝涓€鍧楀疄蹇冪伆鍦ㄤ腑闂翠細鏄惧緱鍍忚绂佺敤鐨勬帶浠躲€?
                        // 闄嶅埌 0.55 鍚庝粛鏄€屾洿涓€х殑涓€妗ｃ€嶏紝浣嗕笉璺冲嚭杩欏鍗＄墖銆?
                        containerColor =
                            if (privilegedReady) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            },
                    ),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Lucide.ShieldCheck,
                        null,
                        tint = if (privilegedReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            if (privilegedReady) {
                                stringResource(R.string.settings_status_privileged_ready)
                            } else {
                                stringResource(R.string.settings_status_privileged_not_running)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            if (privilegedReady) {
                                stringResource(R.string.settings_desc_privileged_ready_detail)
                            } else {
                                stringResource(R.string.settings_desc_privileged_not_running_detail)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // 鐢佃剳 adb 鍚姩鍛戒护锛堝甫璁惧搴忓垪鍙凤紝閬垮厤寮€鐫€妯℃嫙鍣ㄦ椂鍙戦敊璁惧锛?
            SettingsButton(
                icon = Lucide.Terminal,
                title = stringResource(R.string.settings_title_adb_start_service),
                description = stringResource(R.string.settings_desc_adb_start_service),
                onClick = {
                    EmbeddedPrivilegedIo.prepareStartScript(context)
                    showPrivilegedAdbDialog = true
                },
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_data_access)) {
            // 瀵煎叆鏈悎骞惰棰戯紙閫夋嫨鐩綍锛岃瘑鍒苟鍚堝苟 B绔?鍒嗙鐨?m4s 闊宠棰戯級
            SettingsButton(
                icon = Lucide.FolderDown,
                title = stringResource(R.string.settings_title_import_unmerged),
                description = stringResource(R.string.settings_desc_import_unmerged),
                onClick = onOpenPicker,
            )
            SettingsButton(
                icon = Lucide.Clapperboard,
                title = stringResource(R.string.settings_title_bili_merged_import),
                description = stringResource(R.string.settings_desc_bili_merged_import),
                onClick = onOpenMergedPicker,
            )
            // 閿€姣佹巿鏉冩槸**涓嶅彲閫?*鎿嶄綔锛氭棫瀹炵幇鎸傚湪銆屽鍏ユ湭鍚堝苟銆嶈繖涓€琛岀殑闀挎寜涓婏紝
            // 娌℃湁浜屾纭銆佷篃娌℃湁浠讳綍鎻愮ず锛岄暱鎸夎瑙﹀氨浼氫涪鎺夊叏閮?SAF 鎺堟潈锛?223锛夈€?
            // 鐜板湪鏀规垚鐙珛鎸夐挳 + 鏄庣‘纭妗嗐€?
            SettingsButton(
                icon = Lucide.Eraser,
                title = stringResource(R.string.settings_title_clear_bili_auth),
                description = stringResource(R.string.settings_desc_clear_bili_auth),
                onClick = { showClearAuthConfirm = true },
                accent = PresetRose,
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_post_process)) {
            // 鏈悎骞朵笌宸插悎骞惰棰戝叡鐢ㄤ竴涓嚜鍔ㄥ垹闄ゅ紑鍏筹紝瀵煎叆鍚庣粺涓€鍒犻櫎婧愭枃浠?
            SettingsSwitch(
                icon = Lucide.Eraser,
                title = stringResource(R.string.settings_title_bili_auto_delete),
                description = stringResource(R.string.settings_desc_bili_auto_delete),
                checked = settings.biliAutoDelete,
                onCheckedChange = { checked ->
                    // 涓や釜瀛樺偍閿悓姝ュ啓鍏ワ紝淇濊瘉鏈悎骞朵笌宸插悎骞朵袱鏉″鍏ヨ矾寰勮涓轰竴鑷?
                    settingsViewModel.updateSetting(Settings.KEY_BILI_AUTO_DELETE, checked)
                    settingsViewModel.updateSetting(Settings.KEY_BILI_MERGED_AUTO_DELETE, checked)
                },
            )
        }
        SettingsBottomSpacer()
    }

    // 鐢佃剳 adb 鍚姩鍐呯疆鐗规潈鏈嶅姟鐨勫懡浠ゅ璇濇锛堝懡浠ゅ甫璁惧搴忓垪鍙凤紝閬垮厤澶氳澶囨椂鍙戦敊鐩爣锛?

    if (showClearAuthConfirm) {
        PjmAeroDialog(
            onDismissRequest = { showClearAuthConfirm = false },
            title = stringResource(R.string.dialog_title_clear_bili_auth),
            icon = { Icon(Lucide.Eraser, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            confirmButton = {
                // 销毁全部 SAF 授权不可恢复：确认按钮用实心红（DangerConfirmButton），
                // 与入口的淡红（DangerActionButton，见上方「清除 B 站授权」）形成强度递进
                DangerConfirmButton(
                    text = stringResource(R.string.action_confirm_delete),
                    onClick = {
                        showClearAuthConfirm = false
                        // 鐪熸閿€姣侊細閲婃斁鍏ㄩ儴鎸佷箙鍖栨巿鏉冨苟娓呮帀 B 绔欐牴鐩綍璁剧疆
                        context.contentResolver.persistedUriPermissions.forEach {
                            try {
                                context.contentResolver.releasePersistableUriPermission(
                                    it.uri,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                                )
                            } catch (_: Exception) {
                            }
                        }
                        settingsViewModel.updateSetting(Settings.KEY_BILI_ROOT_URI, null)
                        AppNoticeBus.success(title = authRecordsDestroyedMsg)
                    },
                )
            },
            dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = { showClearAuthConfirm = false }) },
        ) {
            Text(stringResource(R.string.dialog_msg_clear_bili_auth), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (showPrivilegedAdbDialog) {
        // 鍏堝脊绐椼€佸啀绠楀懡浠わ細鍙栬澶囧簭鍒楀彿瑕佽蛋绯荤粺璋冪敤锛屼笉鑳芥嫋鎱㈠脊绐楃涓€甯?
        // 绌轰覆鏈変袱绉嶅畬鍏ㄤ笉鍚岀殑鍘熷洜锛氬閮ㄥ瓨鍌ㄤ笉鍙敤 vs. 杩愯鍦ㄥ伐浣滆祫鏂?鍏朵粬鐢ㄦ埛涓嬨€?
        // 涓€璧风畻鍑烘潵锛孶I 鎵嶈兘缁欏嚭姝ｇ‘鎸囧紩锛堝悗鑰呭彧鑳芥敼鐢?Shizuku锛夈€?
        val adbState by produceState(initialValue = "" to false) {
            value =
                withContext(Dispatchers.IO) {
                    val command = EmbeddedPrivilegedIo.getStartCommand(context)
                    command to !EmbeddedPrivilegedIo.isPrimaryUser(context)
                }
        }
        val adbCommand = adbState.first
        val adbCommandSecondaryUser = adbState.second
        PjmAeroDialog(
            onDismissRequest = { showPrivilegedAdbDialog = false },
            title = stringResource(R.string.settings_title_adb_start_service_dialog),
            confirmButton = {
                // 这份弹窗只有一个真实动作（复制命令），取消由 dismissButton 承担 → 主操作档
                PrimaryActionButton(
                    text = stringResource(R.string.action_copy_command),
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("pjm_start", adbCommand))
                        showPrivilegedAdbDialog = false
                        AppNoticeBus.info(title = copiedMsg)
                    },
                    enabled = adbCommand.isNotEmpty(),
                )
            },
            dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = { showPrivilegedAdbDialog = false }) },
        ) {
            Column {
                Text(stringResource(R.string.dialog_label_steps), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.dialog_msg_adb_steps), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(
                                MaterialTheme.shapes.medium,
                            ).background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(12.dp),
                ) {
                    if (adbCommand.isEmpty()) {
                        // getStartCommand 杩斿洖绌轰覆锛氱洿鎺ユ樉绀虹┖鐧芥浼氳鐢ㄦ埛浠ヤ负銆屽懡浠よ繕娌″姞杞藉畬銆?
                        // 鑰屼竴鐩寸瓑锛屽繀椤绘槑纭鏄庡け璐ュ師鍥狅紝骞跺尯鍒嗕袱绉嶆垚鍥犮€?
                        Text(
                            stringResource(
                                if (adbCommandSecondaryUser) {
                                    R.string.dialog_msg_adb_command_secondary_user
                                } else {
                                    R.string.dialog_msg_adb_command_unavailable
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Text(adbCommand, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.dialog_msg_adb_multi_device_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun MaintenanceSettings(
    settingsViewModel: SettingsViewModel,
    onCheckUpdate: () -> Unit,
    onCheckIntegrity: () -> Unit,
    onExportLogs: () -> Unit,
    onClearCache: () -> Unit,
    onClearLogs: () -> Unit,
    onFactoryReset: () -> Unit,
    onRandomShare: () -> Unit,
    refreshToken: Int = 0,
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_asset_maintenance)) {
            SettingsButton(
                icon = Lucide.SquareCheck,
                title =
                    stringResource(
                        R.string.settings_title_clean_duplicates,
                    ),
                description = stringResource(R.string.settings_desc_clean_duplicates),
                onClick = {
                    settingsViewModel.scanForDuplicates()
                },
            )
            SettingsButton(
                icon = Lucide.ShieldCheck,
                title = stringResource(R.string.settings_title_integrity_check),
                description = stringResource(R.string.settings_desc_integrity_check),
                onClick = onCheckIntegrity,
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_update)) {
            SettingsButton(
                icon = Lucide.Download,
                title = stringResource(R.string.settings_title_check_update),
                description = stringResource(R.string.settings_desc_check_update),
                onClick = onCheckUpdate,
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_random_share)) {
            SettingsButton(
                icon = Lucide.Shuffle,
                title = stringResource(R.string.settings_title_random_share),
                description = stringResource(R.string.settings_desc_random_share),
                onClick = onRandomShare,
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_diagnostics)) {
            val ctx = LocalContext.current
            // 显示各自当前占用：缓存 = 临时文件 + 阅读器分页缓存；日志 = files/logs。
            // 只统计「点一下能被清掉」的部分；缩略图（filesDir/thumbnails、filesDir/pjm_thumbnail_cache）
            // 不在其列，也不会被「清除缓存」删除 —— 它们由 ThumbnailCache 跟随源文件，
            // 源文件删掉时同步删除，不需要用户手动清理。
            //
            // ### 为什么用 LaunchedEffect 而不是 produceState(key)
            // 旧实现是 `produceState(0L, refreshToken)`。清理完成后 refreshToken 确实变了，
            // 但清理那一刻 Coil 的 diskCache.clear() 与 File.deleteRecursively 是异步生效的，
            // 立刻统计会读到「还没删完」的旧大小，界面看起来没更新 —— 用户报的
            // 「实际占用缓存并没有实时显示」就是这个。
            // 现在：refreshToken 变化后先等一下让文件系统稳定，再算，并把结果写进 state。
            var cacheBytes by remember { mutableStateOf(0L) }
            var logBytes by remember { mutableStateOf(0L) }
            LaunchedEffect(refreshToken) {
                // 首次进入立刻算；清理后重算时多等一拍，避免读到删了一半的中间态。
                if (refreshToken > 0) delay(150)
                cacheBytes = withContext(Dispatchers.IO) { dirSizeBytes(ctx.cacheDir) }
                logBytes = withContext(Dispatchers.IO) { dirSizeBytes(File(ctx.filesDir, "logs")) }
            }
            // 娓呴櫎缂撳瓨涓庢竻闄ゆ棩蹇楁槸涓や釜鐙珛鍏ュ彛锛屼簰涓嶇壍杩?
            SettingsButton(
                icon = Lucide.Brush,
                title = stringResource(R.string.settings_title_clear_cache_all),
                description = stringResource(R.string.settings_size_now, stringResource(R.string.settings_desc_clear_cache_only_tmp), FileUtils.formatFileSize(cacheBytes)),
                onClick = onClearCache,
            )
            SettingsButton(
                icon = Lucide.FileX,
                title = stringResource(R.string.settings_title_clear_logs),
                description = stringResource(R.string.settings_size_now, stringResource(R.string.settings_desc_clear_logs), FileUtils.formatFileSize(logBytes)),
                onClick = onClearLogs,
            )
            SettingsButton(icon = Lucide.Bug, title = stringResource(R.string.settings_title_export_logs), onClick = onExportLogs)
            SettingsButton(icon = Lucide.RotateCcw, title = stringResource(R.string.settings_title_factory_reset), onClick = onFactoryReset)
        }
        SettingsBottomSpacer()
    }
}
