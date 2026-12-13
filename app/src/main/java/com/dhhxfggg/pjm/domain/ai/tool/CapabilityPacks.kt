package com.dhhxfggg.pjm.domain.ai.tool

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 资源柜能力包：列文件、读内容、看图、改名、删除、查重与清理重复。
 *
 * 这是本应用的核心能力集 —— 内核本身就是资源柜，其余能力都是它的外围。
 * 「查重 / 清理重复」与界面上那个维护工具共用同一套引擎（见 [FindDuplicatesTool]）：
 * 两边结论必须一致，否则用户不知道该信哪个。
 */
@Singleton
class CabinetPack
    @Inject
    constructor(
        private val listTool: CabinetReadTool,
        private val readFileTool: CabinetReadFileTool,
        private val viewImageTool: ViewCabinetImageTool,
        private val randomImageTool: RandomImageTool,
        private val renameTool: CabinetRenameTool,
        private val deleteTool: CabinetDeleteTool,
        private val mediaInfoTool: MediaInfoTool,
        private val bookSummaryTool: BookSummaryTool,
        private val sendToUserTool: SendToUserTool,
        private val findDuplicatesTool: FindDuplicatesTool,
        private val deleteDuplicatesTool: DeleteDuplicatesTool,
    ) : CapabilityPack {
        override val id: String = ID

        override val tools: List<AiTool> =
            listOf(
                listTool,
                readFileTool,
                viewImageTool,
                randomImageTool,
                renameTool,
                deleteTool,
                mediaInfoTool,
                bookSummaryTool,
                sendToUserTool,
                findDuplicatesTool,
                deleteDuplicatesTool,
            )

        companion object {
            const val ID = "cabinet"
        }
    }

/** 诊断能力包：读应用日志，用于排查问题。 */
@Singleton
class DiagnosticsPack
    @Inject
    constructor(
        private val logTool: LogReadTool,
    ) : CapabilityPack {
        override val id: String = ID

        override val tools: List<AiTool> = listOf(logTool)

        companion object {
            const val ID = "diagnostics"
        }
    }

/** 设置能力包：读当前设置、改一项设置（含壁纸、主题、缩放）。 */
@Singleton
class SettingsPack
    @Inject
    constructor(
        private val readTool: SettingsReadTool,
        private val writeTool: SettingsWriteTool,
    ) : CapabilityPack {
        override val id: String = ID

        override val tools: List<AiTool> = listOf(readTool, writeTool)

        companion object {
            const val ID = "settings"
        }
    }

/**
 * 联网能力包：搜索与读网页。
 *
 * 这两个能力**在未配置服务时不会出现在清单里**，过滤发生在
 * [com.dhhxfggg.pjm.domain.ai.ChatService] 装配请求时（按动作类别 SEARCH 过滤），
 * 而不是在这里 —— 注册表只负责「有哪些能力」，不负责「这次能不能用」。
 */
@Singleton
class WebPack
    @Inject
    constructor(
        private val searchTool: WebSearchTool,
        private val readPageTool: ReadWebPageTool,
        private val downloadTool: DownloadUrlTool,
    ) : CapabilityPack {
        override val id: String = ID

        override val tools: List<AiTool> = listOf(searchTool, readPageTool, downloadTool)

        companion object {
            const val ID = "web"
        }
    }
