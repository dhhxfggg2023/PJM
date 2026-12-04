package com.dhhxfggg.pjm.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 接管任务的落库记录（一次「某个媒体文件被接管」就是一行）。
 *
 * 主键取 uri 而非自增 id：MediaStore 的 ContentObserver 会对同一次保存回调多次
 * （连拍/多选/相册刷新），uri 作主键让 [androidx.room.Upsert] 天然幂等，
 * 同一文件永远只有一行，既不会重复入库，也不会刷出重复的失败记录。
 *
 * 必须落库而非只放内存：
 * 1. 失败要让用户看见 —— 设置页显示「有 N 个文件入库成功但原文件删不掉」，
 *    点失败通知可回到删除确认流程；进程被杀后这些记录不能丢。
 * 2. 幂等去重的依据必须跨进程存活。
 *
 * @property uri       媒体文件的 content:// uri（主键）
 * @property status    见 [TakeoverStatus]
 * @property createdAt 首次登记时间（失败记录的展示与清理都按它排序）
 * @property size      登记时该文件的大小（字节）。用于识别「同名的新文件」——
 *   只看路径无法区分「当初那个删不掉的文件」与「用户后来存的同名新文件」，
 *   混淆二者会让自愈逻辑删掉从未进过库的新文件。
 * @property lastModified 登记时该文件的修改时间（**秒**）。与 [size] 一起构成文件身份。
 */
@Entity(
    tableName = "takeover_jobs",
    // 设置页按状态计数与清理（COUNT / IN），无索引即全表扫描
    indices = [Index(value = ["status"])],
)
data class TakeoverJobEntity(
    @PrimaryKey val uri: String,
    val status: String,
    val createdAt: Long = System.currentTimeMillis(),
    val size: Long = 0L,
    val lastModified: Long = 0L,
)

/**
 * 接管任务状态。
 *
 * - [PENDING]        已登记、正在处理；进程被杀会停留在该状态，按失败处理
 * - [IMPORTED]       已入库且原文件已删除/移入回收站 —— 正常收尾
 * - [DELETE_FAILED]  已入库，但原文件既删不掉也移不进回收站（权限问题）→ 通知用户处理
 * - [IMPORT_FAILED]  入库失败，原文件保持不动（绝不删掉没进库的东西）
 */
object TakeoverStatus {
    const val PENDING = "pending"
    const val IMPORTED = "imported"
    const val DELETE_FAILED = "delete_failed"
    const val IMPORT_FAILED = "import_failed"
}
