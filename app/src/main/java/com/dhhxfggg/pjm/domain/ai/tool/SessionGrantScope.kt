package com.dhhxfggg.pjm.domain.ai.tool

/**
 * 「本会话内不再询问」的授权绑定范围。
 *
 * - [PER_TOOL]：整个工具共享一条授权（按工具名记账），适用于日志、查重、随机看图等不按单一文件区分的只读能力。
 * - [PER_CABINET_FILE]：授权绑定到库内实体的权威 `relativePath`，批准读 A 不等于允许静默读 B。
 */
enum class SessionGrantScope {
    PER_TOOL,
    PER_CABINET_FILE,
}
