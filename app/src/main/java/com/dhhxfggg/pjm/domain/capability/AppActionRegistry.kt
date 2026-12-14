package com.dhhxfggg.pjm.domain.capability

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 应用能力的唯一目录。
 *
 * 加一个动作 = 新增一个 [AppAction] 实现 + 在 DI 里 @IntoSet 绑定。
 * AI 的 `list_app_actions` / `get_app_action` / `run_app_action` 都读这一份；
 * 以后 UI 设置页也改成读同一份，才不会出现「界面能点、AI 不能做」。
 */
@Singleton
class AppActionRegistry
    @Inject
    constructor(
        actions: Set<@JvmSuppressWildcards AppAction>,
    ) {
        private val byId = actions.associateBy { it.descriptor.id }

        init {
            require(byId.size == actions.size) {
                "应用能力 id 重复：" +
                    actions
                        .map { it.descriptor.id }
                        .groupingBy { it }
                        .eachCount()
                        .filterValues { it > 1 }
                        .keys
            }
        }

        fun all(): List<AppAction> = byId.values.sortedBy { it.descriptor.id }

        fun byId(id: String): AppAction? = byId[id]
    }
