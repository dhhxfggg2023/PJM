package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiBalanceQuery
import com.dhhxfggg.pjm.domain.ai.backup.AiPackageIo
import com.dhhxfggg.pjm.domain.ai.backup.PackageIoException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 领域层失败原因的类型化：余额摘要标签由界面注入；AI 包读写异常按类别收敛、不把中文异常当文案。
 */
class DomainFailureTypingTest {
    private object ZhLabels : AiBalanceQuery.BalanceLabels {
        override fun toppedUp(amount: String): String = "充值 $amount"

        override fun granted(amount: String): String = "赠送 $amount"

        override fun total(
            currency: String,
            amount: String,
        ): String = "$currency $amount"

        override val detailOpen: String = "（"
        override val detailSeparator: String = "，"
        override val detailClose: String = "）"
    }

    private object EnLabels : AiBalanceQuery.BalanceLabels {
        override fun toppedUp(amount: String): String = "Top-up $amount"

        override fun granted(amount: String): String = "Granted $amount"

        override fun total(
            currency: String,
            amount: String,
        ): String = "$currency $amount"

        override val detailOpen: String = " ("
        override val detailSeparator: String = ", "
        override val detailClose: String = ")"
    }

    @Test
    fun balanceSummaryUsesInjectedLocalizedLabels() {
        val balance =
            AiBalanceQuery.Balance(
                available = true,
                lines =
                    listOf(
                        AiBalanceQuery.BalanceLine(currency = "CNY", total = "120.00", granted = "10.00", toppedUp = "100.00"),
                        AiBalanceQuery.BalanceLine(currency = "USD", total = "5.00", granted = null, toppedUp = null),
                    ),
            )
        assertEquals("CNY 120.00（充值 100.00，赠送 10.00）  |  USD 5.00", balance.summary(ZhLabels))
        val en = balance.summary(EnLabels)
        assertEquals("CNY 120.00 (Top-up 100.00, Granted 10.00)  |  USD 5.00", en)
        assertTrue("英文标签下摘要不应出现中文", en.none { it in '\u4e00'..'\u9fff' })
    }

    @Test
    fun packageFailureOfKeepsTypedHostReasonsAndExternalDetail() {
        assertEquals(AiPackageIo.PackageFailure.TooLarge, AiPackageIo.failureOf(PackageIoException(AiPackageIo.PackageFailure.TooLarge)))
        assertEquals(AiPackageIo.PackageFailure.Unreadable, AiPackageIo.failureOf(PackageIoException(AiPackageIo.PackageFailure.Unreadable)))
        val external = IllegalStateException("Permission Denial: reading provider")
        val technical = AiPackageIo.failureOf(external) as AiPackageIo.PackageFailure.Technical
        assertEquals("Permission Denial: reading provider", technical.detail)
    }
}
