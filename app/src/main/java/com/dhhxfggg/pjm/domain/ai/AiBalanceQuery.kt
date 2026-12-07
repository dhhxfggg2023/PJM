package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 查账户余额。
 *
 * ### 为什么只有部分服务能做
 * 余额不是 OpenAI 兼容协议的一部分。目前已知有官方接口的是 DeepSeek：
 * `GET {base}/user/balance`，返回 `is_available` 与按币种分组的余额。
 * 其他服务（OpenAI / 智谱 / Kimi）没有等价的公开端点 ——
 * **不猜、不爬控制台页面**，只对声明支持的服务显示这一行。
 *
 * 这与「读不到就不显示」是同一条原则：编一个数字出来比不显示更糟，
 * 用户会拿它当真实余额。
 *
 * ### 免责
 * 这是只读的 GET，不产生 token 消耗。失败（网络、Key 过期、服务端改接口）
 * 一律返回 null，不弹错误 —— 余额是附加信息，不该打断主流程。
 */
@Singleton
class AiBalanceQuery
    @Inject
    constructor() {
        private val client =
            OkHttpClient
                .Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()

        /**
         * 这个服务是否支持查余额。
         *
         * 按**预设 id** 判断而不是按地址匹配：用户可能把 DeepSeek 的地址改成了中转站，
         * 那时 `/user/balance` 不一定存在；而预设 id 是「这份档案来自哪个模板」的稳定标识。
         */
        fun supports(presetId: String?): Boolean = presetId == PRESET_DEEPSEEK

        /**
         * 查一次余额。
         *
         * @return 成功时的余额描述；不支持 / 失败 / 无数据都返回 null
         */
        suspend fun fetch(
            baseUrl: String,
            apiKey: String?,
        ): Balance? =
            withContext(Dispatchers.IO) {
                if (baseUrl.isBlank() || apiKey.isNullOrBlank()) return@withContext null
                val endpoint = baseUrl.trimEnd('/') + "/user/balance"
                runCatching {
                    val request =
                        Request
                            .Builder()
                            .url(endpoint)
                            .header("Authorization", "Bearer " + apiKey)
                            .get()
                            .build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@use null
                        parse(response.body?.string().orEmpty())
                    }
                }.getOrElse {
                    PjmLogger.w(TAG, "查余额失败: ${it.javaClass.simpleName}")
                    null
                }
            }

        /**
         * 解析余额响应。
         *
         * 官方示例：
         * ```json
         * {"is_available":true,
         *  "balance_infos":[{"currency":"CNY","total_balance":"110.00",
         *                    "granted_balance":"10.00","topped_up_balance":"100.00"}]}
         * ```
         * 金额是**字符串**（保留两位小数），不能按数字解析。
         * 多币种时全部列出 —— 只取第一个会把另一种币种的余额藏起来。
         */
        private fun parse(body: String): Balance? =
            runCatching {
                val root = Json.parseToJsonElement(body).jsonObject
                val available = (root["is_available"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: true
                val infos = root["balance_infos"] as? JsonArray ?: return@runCatching null
                val lines =
                    infos.mapNotNull { element ->
                        val obj = element as? JsonObject ?: return@mapNotNull null
                        val currency = obj["currency"]?.jsonPrimitive?.content ?: return@mapNotNull null
                        val total = obj["total_balance"]?.jsonPrimitive?.content ?: return@mapNotNull null
                        // 充值额与赠送额分开给：用户想知道「还能用多久」时，
                        // 赠送额度通常是会过期的，混在总额里看不出这件事。
                        val granted = obj["granted_balance"]?.jsonPrimitive?.content
                        val topped = obj["topped_up_balance"]?.jsonPrimitive?.content
                        BalanceLine(currency = currency, total = total, granted = granted, toppedUp = topped)
                    }
                if (lines.isEmpty()) return@runCatching null
                Balance(available = available, lines = lines)
            }.getOrElse {
                PjmLogger.w(TAG, "解析余额响应失败: ${it.javaClass.simpleName}")
                null
            }

        /** 账户是否还有可用余额 + 按币种列出的余额 */
        data class Balance(
            val available: Boolean,
            val lines: List<BalanceLine>,
        ) {
            /** 一行摘要，给设置页那一行小字用；多币种用「|」分隔 */
            val summary: String
                get() =
                    lines.joinToString("  |  ") { line ->
                        val detail =
                            buildList {
                                line.toppedUp?.let { add("充值 $it") }
                                line.granted?.let { add("赠送 $it") }
                            }
                        line.currency + " " + line.total +
                            if (detail.isEmpty()) "" else "（" + detail.joinToString("，") + "）"
                    }
        }

        /** 单个币种的余额 */
        data class BalanceLine(
            val currency: String,
            val total: String,
            val granted: String?,
            val toppedUp: String?,
        )

        companion object {
            private const val TAG = "AiBalanceQuery"

            /** 目前唯一提供官方余额接口的预设 */
            private const val PRESET_DEEPSEEK = "deepseek"
        }
    }
