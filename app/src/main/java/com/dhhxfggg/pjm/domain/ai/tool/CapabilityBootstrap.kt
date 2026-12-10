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
 * ### 隔离边界在哪：注册期按包隔离，构造期不是
 * 说清楚这一点很重要，否则「单包失败不打断启动」会被理解成比实际更强的东西。
 *
 * - **构造期**（Hilt 创建各个包）：集合是一次性建好的，任何一个包的构造函数抛异常，
 *   整个集合都拿不到 —— 这是**全有全无**。不为此再加一层延迟创建：
 *   现有 4 个包的构造函数只收工具实例、不碰磁盘也不读配置，
 *   真在构造期炸掉的依赖（Room、DataStore）坏的是整个 App，不是某个能力。
 * - **注册期**（[install] 里逐个 [AiToolRegistry.register]）：这里按包隔离，
 *   一个包重名冲突只让它自己不生效，其余包照常注册。
 *   这也是**现实里会发生的**那种失败（将来加进来的包撞了名字），
 *   所以才值得为它做隔离和上报。
 *
 * 构造期的失败由调用方（`MainApplication`）接住并提示，不让它悄悄退化成「AI 没有工具」。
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
         * 单个包失败**不能打断启动**：一个包有问题应该是「那个包的能力不可用」，
         * 而不是「整个 App 起不来」。失败的包记日志并跳过，其余包照常注册。
         *
         * @return 注册失败的包标识。调用方据此提示用户 ——
         *   能力静默缺失是「AI 莫名不会做某件事」的典型成因，只写日志没人看得见。
         */
        fun install(): List<String> {
            val failed = mutableListOf<String>()
            val seenIds = mutableSetOf<String>()

            packs.forEach { pack ->
                // 包 id 撞车是**静默覆盖**：注册表把它当成「同 id 重复注册」。
                // 那对进程重建是对的，对两个不同包撞车就是灾难 ——
                // 后一个顶掉前一个，而且卸载任意一个都让另一个的能力消失。
                // 这里先拦下来，比等用户发现「少了个功能」便宜得多。
                if (!seenIds.add(pack.id)) {
                    PjmLogger.w(TAG, "能力包标识重复，已跳过：${pack.id}")
                    failed.add(pack.id)
                    return@forEach
                }

                runCatching { registry.register(pack) }
                    .onFailure {
                        PjmLogger.w(TAG, "能力包注册失败，已跳过：${pack.id}（${it.message}）")
                        failed.add(pack.id)
                    }
            }

            if (failed.isEmpty()) {
                PjmLogger.i(TAG, "能力装配完成：${registry.packIds().size} 个包 / ${registry.all().size} 个能力")
            }
            return failed
        }

        private companion object {
            const val TAG = "CapabilityBootstrap"
        }
    }
