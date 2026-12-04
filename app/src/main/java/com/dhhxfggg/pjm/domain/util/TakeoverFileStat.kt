package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File

/**
 * 取 URI 指向文件的大小与修改时间（接管身份用）。
 *
 * 与 [TakeoverIdentity] 分开：这个对象要碰 Android 框架（ContentResolver / MediaStore），
 * 没法在纯 JVM 单测里跑；[TakeoverIdentity] 只做纯粹的比较，必须能脱离 Android 单测。
 *
 * 取不到时一律返回 0 —— 0 表示「身份未知」，账本遇到身份未知的行时
 * 不会执行基于身份判断的破坏性删除（见 [TakeoverIdentity.sameFile]）。
 */
internal object TakeoverFileStat {
    /**
     * 文件大小（字节）。取不到时为 0。
     *
     * 优先走真实路径（目录深扫通道拿得到 DATA 列），其次走 ContentResolver 查询
     * （媒体库通道拿 content:// URI）。
     */
    fun size(
        context: Context,
        uri: Uri,
    ): Long {
        realPath(context, uri)?.let { path ->
            runCatching { File(path).length() }.getOrNull()?.let { return it }
        }
        return queryLong(
            context,
            uri,
            OpenableColumns.SIZE,
        )
    }

    /**
     * 文件修改时间（**秒**）。取不到时为 0。
     *
     * 统一到秒：MediaStore 的 DATE_MODIFIED 本身就是秒，File.lastModified() 是毫秒。
     * 不统一的话同一文件在两条通道会算出两个身份，白白当成两个文件各导入一份。
     */
    fun lastModifiedSec(
        context: Context,
        uri: Uri,
    ): Long {
        realPath(context, uri)?.let { path ->
            runCatching { File(path).lastModified() / 1000L }.getOrNull()?.let { return it }
        }
        // 媒体库通道：DATE_MODIFIED 就是秒
        return queryLong(
            context,
            uri,
            MediaStore.MediaColumns.DATE_MODIFIED,
        )
    }

    /** 取 URI 对应的真实磁盘路径；取不到时为 null */
    private fun realPath(
        context: Context,
        uri: Uri,
    ): String? {
        if (uri.scheme == "file") return uri.path
        return runCatching {
            context.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    /** 查一列数值；列不存在或查询失败时返回 0 */
    private fun queryLong(
        context: Context,
        uri: Uri,
        column: String,
    ): Long =
        runCatching {
            context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else 0L
            } ?: 0L
        }.getOrDefault(0L)
}
