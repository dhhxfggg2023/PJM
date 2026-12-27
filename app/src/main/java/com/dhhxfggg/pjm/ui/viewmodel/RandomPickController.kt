package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.Immutable
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetNaming
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.ProgressChains
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * 直接分享源文件的结果。
 *
 * @param paths 抽取到的源文件绝对路径，交给系统分享
 * @param skipped 抽到但已不在磁盘上的数量；据实告知用户，而不是静默少发
 */
@Immutable
data class RandomPickResult(
    val paths: List<String>,
    val skipped: Int,
)

/**
 * 「随机图片」的控制器（打包成 .pjm 容器 / 直接分享源文件）。
 *
 * 从 SettingsViewModel 中拆出：抽取、进度上报、失败清理都在这里，
 * ViewModel 只做门面转发，UI 调用契约不变。
 *
 *
 * @param app Application（用于 getString / 库内路径解析）
 * @param fileDao 数据库访问（按分类随机取行）
 * @param scope 协程作用域（通常传 viewModelScope）
 */
class RandomPickController(
    private val app: Application,
    private val fileDao: FileDao,
    private val scope: CoroutineScope,
) {
    /**
     * 从图片库随机抽取 count 张图片，打包成单个 .pjm 容器存入 PJM 库。
     * 完成后用户可在 PJM 分类里分享给好友。
     *
     * @param count 抽取数量
     * @param onDone 完成回调：true 成功，false 表示图片库为空或失败
     */
    fun randomPickAndEncrypt(
        count: Int,
        onDone: (Boolean) -> Unit = {},
    ) {
        scope.launch {
            // 同一任务（打包）防连点，不同任务可并发
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_ENCRYPT)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                onDone(false)
                return@launch
            }
            try {
                val stages = ProgressChains.ENCRYPT

                fun report(
                    p: Float,
                    msg: String,
                    isError: Boolean = false,
                ) {
                    CabinetManager.updateProgress(p, msg, taskId = CabinetManager.TASK_ENCRYPT, isError = isError, stages = stages)
                }
                report(0.05f, app.getString(R.string.status_random_pick))
                // 从图片库随机取 count 张，不足时取全部
                val entities = pickRandomImages(count.coerceIn(1, MAX_RANDOM_PICK))
                if (entities.isEmpty()) {
                    AppNoticeBus.warning(title = app.getString(R.string.toast_random_pick_empty))
                    onDone(false)
                    return@launch
                }
                // 实体 → 库内文件 → Uri，任一步失败即跳过该条
                val images =
                    entities.mapNotNull { entity ->
                        val f = CabinetManager.getFileFromEntity(app, entity)
                        if (f.exists()) Uri.fromFile(f) else null
                    }
                if (images.isEmpty()) {
                    AppNoticeBus.warning(title = app.getString(R.string.toast_random_pick_empty))
                    onDone(false)
                    return@launch
                }
                report(0.1f, app.getString(R.string.status_encrypting))
                val timeStamp = CabinetNaming.readableTimestamp()
                // 抽取数量有限，不需要分卷，直接生成单个 .pjm 容器
                val result =
                    CabinetManager.packUrisSingle(
                        context = app,
                        uris = images,
                        category = CabinetManager.CAT_PJM,
                        baseName = "Random_$timeStamp",
                        fileDao = fileDao,
                        onProgress = { p ->
                            // packUrisSingle 已映射到 ENCRYPT 链的 0–0.94：
                            // 前段 0–0.88 为加密写入，后段 0.88–0.94 为写索引与刷新
                            val chained =
                                if (p <= 0.88f) {
                                    0.1f + 0.78f * (p / 0.88f)
                                } else {
                                    0.88f + 0.06f * ((p - 0.88f) / 0.06f)
                                }
                            report(chained.coerceIn(0f, 0.94f), app.getString(R.string.status_encrypting))
                        },
                    )
                if (result.isSuccess) {
                    report(1f, app.getString(R.string.toast_random_pick_done, images.size))
                    AppNoticeBus.success(title = app.getString(R.string.toast_random_pick_done, images.size))
                    onDone(true)
                } else {
                    report(0f, app.getString(R.string.error_export_failed_simple), isError = true)
                    onDone(false)
                }
                delay(1500)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 打包失败（空间不足、源文件被删）不能让进程崩掉：
                // viewModelScope 没有全局 CoroutineExceptionHandler。
                PjmLogger.e("RandomPick", "随机打包失败: ${e.javaClass.simpleName}", e as? Exception)
                onDone(false)
            } finally {
                // 取消或异常路径同样要释放占位，否则 TASK_ENCRYPT 会永久卡死
                CabinetManager.clearProgress(CabinetManager.TASK_ENCRYPT)
                CabinetManager.endOperation(CabinetManager.TASK_ENCRYPT)
            }
        }
    }

    /**
     * 随机抽取图片并直接分享源文件，不打包成 .pjm。
     *
     * 与 [randomPickAndEncrypt] 的差别只在最后一步：这里不改动文件字节，
     * 把抽到的原图逐个交给系统分享。抽到但磁盘上已不存在的会被跳过，
     * 数量经 [onPicked] 据实回报，避免「以为发了 N 张、实际少了」。
     *
     * 分享动作由调用方（Activity/Compose）执行 —— 这里不持有启动 Activity 的职责。
     */
    fun randomPickForDirectShare(
        count: Int,
        onPicked: (RandomPickResult) -> Unit = {},
    ) {
        scope.launch {
            val entities =
                runCatching { pickRandomImages(count.coerceIn(1, MAX_RANDOM_PICK)) }
                    .getOrDefault(emptyList())
            if (entities.isEmpty()) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_random_pick_empty))
                onPicked(RandomPickResult(emptyList(), 0))
                return@launch
            }
            val files =
                entities.mapNotNull { entity ->
                    CabinetManager.getFileFromEntity(app, entity).takeIf { it.exists() }
                }
            if (files.isEmpty()) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_random_pick_empty))
                onPicked(RandomPickResult(emptyList(), entities.size))
                return@launch
            }
            onPicked(RandomPickResult(files.map { it.absolutePath }, entities.size - files.size))
        }
    }

    /**
     * 按记录数生成不重复的随机 offset 集合，再逐条取行。
     *
     * 用 `COUNT + OFFSET` 而不是 `ORDER BY RANDOM()` 全表排序：
     * 四万行时可从「数秒 + 临时表」降到 O(k log n)。
     * offset 因并发删改落空（返回 null）时跳过该条，返回实际取到的数量。
     */
    private suspend fun pickRandomImages(count: Int): List<com.dhhxfggg.pjm.data.model.FileEntity> {
        val total = fileDao.getCountByCategory(CabinetManager.CAT_IMAGES)
        if (total <= 0) return emptyList()
        val wanted = count.coerceAtMost(total)
        // 稀疏 Fisher–Yates：只维护 wanted 个选中 offset，空间是 O(wanted) 而非 O(total)。
        // 四万行里抽 50 张不必物化四万个 Int，也不会像「随机抽不重复」那样
        // 在 wanted 接近 total 时退化成赠券收集问题。
        // picked 只在被交换到的槽位记录覆盖值，其余槽位隐式等于自身下标；
        // 取 0..wanted-1 槽位即为一次均匀随机排列的前 N 个。
        val picked = HashMap<Int, Int>(wanted * 2)
        for (j in 0 until wanted) {
            val i = j + Random.nextInt(total - j)
            val a = picked[j] ?: j
            val b = picked[i] ?: i
            picked[j] = b
            picked[i] = a
        }
        val offsets = (0 until wanted).map { j -> picked[j] ?: j }
        return offsets.mapNotNull { offset -> fileDao.getFileByOffset(CabinetManager.CAT_IMAGES, offset) }
    }

    companion object {
        /**
         * 随机抽取的数量上限。
         *
         * 直发源文件时上限不宜过大：接收方对一次性多图各有下限，
         * 界面上的快捷档位（5/10/20/50）也正好与之对齐。
         */
        const val MAX_RANDOM_PICK = 50
    }
}
