package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiBalanceQuery
import java.util.Locale

/**
 * 把领域层的余额结构按当前语言拼成一行摘要。
 *
 * 数值与币种原样保留；「充值 / 赠送」、括号与分隔符走字符串资源，
 * 英文界面下不再出现中文标签。领域层只定义 [AiBalanceQuery.BalanceLabels] 接口。
 */
@Composable
internal fun balanceSummary(balance: AiBalanceQuery.Balance): String {
    // 取「模板 + 单个 %s 占位」：金额是外部数据，作为参数代入而不是拼进格式串。
    val toppedUpTemplate = stringResource(R.string.ai_balance_topped_up, "%s")
    val grantedTemplate = stringResource(R.string.ai_balance_granted, "%s")
    val labels =
        object : AiBalanceQuery.BalanceLabels {
            override fun toppedUp(amount: String): String = String.format(Locale.ROOT, toppedUpTemplate, amount)

            override fun granted(amount: String): String = String.format(Locale.ROOT, grantedTemplate, amount)

            override fun total(
                currency: String,
                amount: String,
            ): String = "$currency $amount"

            override val detailOpen: String = stringResource(R.string.ai_balance_detail_open)
            override val detailSeparator: String = stringResource(R.string.ai_balance_detail_sep)
            override val detailClose: String = stringResource(R.string.ai_balance_detail_close)
        }
    return balance.summary(labels)
}
