package com.dhhxfggg.pjm.domain.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dhhxfggg.pjm.domain.util.UpdateChecker

/**
 * 应用自更新完成后清理缓存里的安装包。
 *
 * 系统安装器通过 FileProvider 读取下载好的 `pjm_update.apk` 后替换应用；
 * 新版本第一次拉起时旧进程已经结束，不会再有「谁负责删掉这次下载」的代码路径，
 * 因此由系统发出的 `ACTION_MY_PACKAGE_REPLACED` 广播作为最终清理者。
 * 广播只在应用真正被替换后送达，不依赖任何额外权限。
 */
class UpdateCleanupReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            UpdateChecker.cleanupDownloadedApk(context.applicationContext)
        }
    }
}
