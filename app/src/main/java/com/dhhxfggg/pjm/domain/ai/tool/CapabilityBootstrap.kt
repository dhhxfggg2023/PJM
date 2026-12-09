package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.domain.util.PjmLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把已登记的能力包装进注册表。
 *
 * ### 为什么注册是一个显式动作，而不是注册表自己去收
 * 注册表是**能力目录**，目录的内容必须由某个所有者写进去。
 * 如果注册表自己注入 `Set<CapabilityPack>`，它就从「目录」变成「容器」——
 * 谁都能往里加，没人知道某个能力是哪个包带进来的，
 * 「卸载一个包」也就没有落点（见 [CapabilityPack] 的注释）。
 *
 * ### 幂等
 * 进程重建会再跑一遍。同 id 的包重复注册按覆盖处理，
 * 所以这里不需要「注册过就跳过」的状态 —— 有状态反而会在配置变更时错乱。
 */
@Singleton
class CapabilityBootstrap
    @Inject
    constructor(
        private val registry: AiToolRegistry,
        private val packs: Set<@JvmSuppressWildcards CapabilityPack>,
    ) {
        /**
         * 注册全部能力包。
         *
         * 单个包注册失败**不能打断启动**：一个包有问题应该是「那个包的能力不可用」，
         * 而不是「整个 App 起不来」。失败记日志并跳过，其余包照常注册。
         */
        fun install() {
            packs.forEach { pack ->
                runCatching { registry.register(pack) }
                    .onFailure { PjmLogger.w(TAG, "能力包注册失败，已跳过：${pack.id}（${it.message}）") }
            }
        }

        private companion object {
            const val TAG = "CapabilityBootstrap"
        }
    }
