package com.dhhxfggg.pjm.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.backup.AiPackageIo

/**
 * AI 记忆包/知识包读写失败原因的界面文案。
 *
 * 领域层（[AiPackageIo.PackageFailure]）只描述失败类别；这里按当前语言映射为资源文案。
 * 外部异常（IO、SAF provider 报错）保留原样作为技术细节。
 */
@Composable
internal fun packageFailureText(failure: AiPackageIo.PackageFailure): String =
    when (failure) {
        AiPackageIo.PackageFailure.TooLarge -> stringResource(R.string.ai_package_fail_too_large)
        AiPackageIo.PackageFailure.Unreadable -> stringResource(R.string.ai_package_fail_unreadable)
        AiPackageIo.PackageFailure.CreateExportDirFailed -> stringResource(R.string.ai_package_fail_create_dir)
        AiPackageIo.PackageFailure.WriteExportFailed -> stringResource(R.string.ai_package_fail_write)
        is AiPackageIo.PackageFailure.Technical -> failure.detail
    }
