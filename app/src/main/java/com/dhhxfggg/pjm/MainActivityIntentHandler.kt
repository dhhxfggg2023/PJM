package com.dhhxfggg.pjm

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.service.TakeoverNotifications
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CryptoUtils
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.ui.navigation.Screen
import com.dhhxfggg.pjm.ui.navigation.ShortcutRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 外部 Intent 入口（分享 / 快捷方式 / 通知）的解析与分发。
 *
 * 从 [MainActivity] 抽出来的原因：这块是「外部不可信输入 → 可信内部动作」的边界，
 * 独立成文件后安全过滤（scheme 白名单、数量上限、PJM 魔数判定）有唯一的阅读位置，
 * 也便于单测覆盖解析逻辑。
 *
 * ### 为什么不自己持有界面状态
 * 它要写四个 `mutableStateOf`（初始路由、混淆请求、接管删除等待、分享网关 uri）。
 * 这些状态的所有权仍在 [MainActivity]：本类只通过构造时传入的回调请求写入，
 * 不复制、不新建状态源 —— 否则 Compose 看不到 Activity 作用域里的那批状态，
 * 界面不会刷新。
 *
 * `handleIntent` 在 `onCreate` 与 `onNewIntent` 各调用一次，语义与拆分前一致。
 */
internal class MainActivityIntentHandler(
    private val activity: MainActivity,
    /** 接管删除失败通知：登记待发起的系统删除（由 onResume 消费，此时 Activity 才 RESUMED） */
    private val onSystemDeleteRequested: (List<Uri>) -> Unit,
    /** 快捷方式要求跳到某个初始路由 */
    private val onInitialRoute: (String) -> Unit,
    /** 「混淆」快捷方式：登记一次待弹出的文件选择器 */
    private val onEncryptRequested: () -> Unit,
    /** 非 PJM 文件：交给分享网关让用户选择「入库 / 打包加密」 */
    private val onShareUris: (List<Uri>) -> Unit,
    /** 识别为 PJM 加密包：直接解密入库 */
    private val onPjmArchives: (List<Uri>) -> Unit,
) {
    fun handleIntent(intent: Intent?) {
        if (intent == null) return
        // 「应用接管」删除失败通知：把「已入库但原文件没删掉」的 uri 送回原来的删除确认弹窗，
        // 由用户走系统删除流程重试（后台服务自己拿不到授权弹窗，只能借前台这一步）。
        val takeoverFailedUris = intent.getStringArrayExtra(TakeoverNotifications.EXTRA_FAILED_URIS)
        if (!takeoverFailedUris.isNullOrEmpty()) {
            val all = takeoverFailedUris.mapNotNull { raw -> runCatching { Uri.parse(raw) }.getOrNull() }
            // 超出 20 个要**如实告知**（#123）：静默 take(20) 会让用户以为全部处理完了，
            // 而剩下的 uri 根本没进待删列表。
            val uris = all.take(20)
            if (all.size > uris.size) {
                PjmLogger.w("MainActivity", "接管失败通知共 ${all.size} 个，本次只处理前 ${uris.size} 个")
                AppNoticeBus.warning(
                    title = activity.getString(R.string.toast_takeover_partial, all.size, uris.size),
                )
            }
            if (uris.isNotEmpty()) {
                PjmLogger.i("MainActivity", "接管失败通知：${uris.size} 个原文件待处理")
                // 直接走系统删除请求（用户点通知的本意就是「把这些删掉」）：
                // 只把 uri 塞进自定义弹窗不够 —— 弹窗最后用 contentResolver.delete 逐条删，
                // 在 Android 11+ 没有全盘访问时同样是 SecurityException，用户点两次还是删不掉。
                // triggerSystemDelete 会优先弹系统授权框；系统框不可用时才回退自定义弹窗。
                // 这里只登记、不立即 launch：handleIntent 在 onCreate 里跑，此时 Activity 还没
                // RESUMED，此时 launch 一个 IntentSender 在部分 ROM 上会抛 IllegalStateException；
                // 真正的发起放在 onResume（见 pendingSystemDeleteForTakeover 的消费点）。
                onSystemDeleteRequested(uris)
                return
            }
        }
        // 桌面快捷方式（#6）：路由走 data URI（pjm://shortcut/<动作>）。
        // 系统注入的是 EXTRA_SHORTCUT_ID，键名不是 getStringExtra("shortcutId")，
        // 按后者读永远取不到、只会打开主界面，所以这里按 data URI 解析。
        when (ShortcutRoute.parse(intent.data?.toString())) {
            ShortcutRoute.ACTION_CABINET -> {
                onInitialRoute(Screen.FileViewer.createRoute(CabinetManager.CAT_OTHERS))
                return
            }
            ShortcutRoute.ACTION_ENCRYPT -> {
                // 「混淆」快捷方式：落到主界面并直接弹出混淆入口（文件选择器）。
                // 没有独立的混淆页，直接复用分享进来的同一条路径。
                onInitialRoute(Screen.Main.route)
                onEncryptRequested()
                return
            }
            else -> Unit
        }
        val uris =
            when (intent.action) {
                Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { listOf(it) }
                Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                Intent.ACTION_VIEW -> intent.data?.let { listOf(it) }
                else -> null
            } ?: return
        // 核心加固：外部 Intent 是不可信输入 —— 限制数量与 scheme，避免被第三方
        // 利用 MANAGE_EXTERNAL_STORAGE 触发批量导入/填满存储（confused deputy）。
        // **先 filter 再 take（#124）**：先 take 的话，前 200 项里若混入大量非 content/file 项，
        // 后面的合法文件会被直接截断丢弃。
        val safeUris = uris.filter { it.scheme == "content" || it.scheme == "file" }.take(200)
        if (safeUris.isEmpty()) return
        // 拿持久化读权限最多是 200 次跨进程调用，放在主线程同步跑会让首帧明显卡顿。
        // 所以放到下面协程的 IO 段里、且排在判定与入库之前，保证时序不变。
        // 拆分 PJM 与其他文件：
        // - PJM 加密包（含 .pjm.N 分卷）→ 自动解密并导入，无需确认
        // - 其他文件 → 弹出选择（合并入库 / 打包加密）
        //
        // 所有判定合并到【一次】handleStore 调用。
        // 若先按文件名送走一批 pjm，再另起一次按魔数送走第二批 —— 同一次分享会触发
        // 两次 CabinetService.startStore，而第二个会被同 taskId 的防连点直接忽略：
        // 第二批文件静默不入库，用户毫无感知。
        activity.lifecycleScope.launch {
            val (allPjm, rest) =
                withContext(Dispatchers.IO) {
                    // 权限必须先于后面的判空/入库拿到，同一段串行代码天然有序
                    activity.grantPersistableRead(safeUris)
                    val (namedPjm, remaining) =
                        safeUris.partition { FileUtils.isPjmFile(FileUtils.getFileName(activity, it)) }
                    val (detectedPjm, others) =
                        remaining.partition { CryptoUtils.isPjmUri(activity, it) }
                    (namedPjm + detectedPjm) to others
                }
            if (allPjm.isNotEmpty()) {
                AppNoticeBus.info(title = activity.getString(R.string.toast_pjm_archive_detected))
                onPjmArchives(allPjm)
            }
            if (rest.isNotEmpty()) onShareUris(rest)
        }
    }
}

/**
 * 批量拿持久化读权限（跨进程调用，放 IO 线程执行）。
 *
 * 单个 uri 失败（provider 不支持 / 授权已失效）只忽略该条，不影响其它 uri 与后续导入。
 */
internal fun Context.grantPersistableRead(uris: List<Uri>) {
    uris.forEach { uri ->
        try {
            if (uri.authority != "$packageName.fileprovider") {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (e: Exception) {
            // 权限没拿到时后续导入才会失败（常见：ACTION_SEND 的 URI 本就不可持久化）。
            // 记一笔 authority，排查「导入突然失败」时才知道是权限链路断了。
            PjmLogger.i("MainActivityIntentHandler", "持久化读权限失败: " + uri.authority + " (" + e.javaClass.simpleName + ")")
        }
    }
}
