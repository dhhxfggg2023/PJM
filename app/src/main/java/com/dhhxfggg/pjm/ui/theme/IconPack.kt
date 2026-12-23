package com.dhhxfggg.pjm.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import com.composables.icons.lucide.*

/**
 * 应用图标接口：界面只通过这里取图标，不直接引用具体图标库。
 *
 * 统一采用 Lucide（ISC 许可）：描边风格一致（24 网格 / 2px / 圆头），
 * 与 Material Icons 的粗笔画混用会让同一张卡片上出现两种线条。
 * 该库已是项目依赖，换库只需要改本文件的一个实现。
 *
 * `@Immutable`：全 App 唯一实现是无状态单例 [LucideIconPack]，实例终生不变；
 * 标在接口上让上百个接收 `iconPack: IconPack` 的组件直接拿到 `===` 快路径。
 */
@Immutable
interface IconPack {
    val home: ImageVector
    val discovery: ImageVector
    val settings: ImageVector
    val chat: ImageVector

    val catPjm: ImageVector
    val catBiliVideos: ImageVector
    val catImages: ImageVector
    val catVideos: ImageVector
    val catAudios: ImageVector
    val catTexts: ImageVector
    val catOthers: ImageVector

    // 动作
    val actionShare: ImageVector
    val actionDelete: ImageVector
    val actionSearch: ImageVector
    val actionRename: ImageVector
    val actionExport: ImageVector
    val actionImport: ImageVector
    val actionFilter: ImageVector
    val actionSort: ImageVector
    val actionSelectAll: ImageVector
    val actionClose: ImageVector
    val actionMore: ImageVector
    val actionCopy: ImageVector

    /** 记住（把一条内容存进长期记忆） */
    val actionBookmark: ImageVector
    val actionRotate: ImageVector
    val actionOpen: ImageVector
    val actionChevron: ImageVector
    val actionSend: ImageVector

    /** 发图片：聊天输入条上的「选图」入口 */
    val actionImage: ImageVector
    val actionNewChat: ImageVector

    /** 停止生成（方块） */
    val actionStop: ImageVector

    /** 播放（聊天里的视频封面、音频气泡） */
    val actionPlay: ImageVector

    /** 暂停（音频气泡正在播时） */
    val actionPause: ImageVector

    /** 向下箭头（回到底部） */
    val actionChevronDown: ImageVector

    /** 外部链接（去服务商网站拿 Key） */
    val actionExternalLink: ImageVector

    /** 体检（连通性自检） */
    val actionTestTube: ImageVector

    /** 列出模型（拉取模型列表） */
    val actionListPlus: ImageVector

    /** 标签（模型名） */
    val actionTag: ImageVector

    /** 返回 */
    val actionBack: ImageVector

    /** 选中勾 */
    val actionCheck: ImageVector

    /** 当前选中／单选标记 */
    val actionRadioChecked: ImageVector

    /** 增加一项（新建人格 / 添加服务） */
    val actionPlus: ImageVector

    /** 人格（角色扮演） */
    val persona: ImageVector

    // 文件类型
    val fileImage: ImageVector
    val fileVideo: ImageVector
    val fileAudio: ImageVector
    val fileDoc: ImageVector
    val fileArchive: ImageVector
    val fileApk: ImageVector
    val fileGeneric: ImageVector

    // 设置项
    val setTheme: ImageVector
    val setContrast: ImageVector
    val setBackground: ImageVector
    val setPermission: ImageVector
    val setData: ImageVector
    val setBackup: ImageVector
    val setUpdate: ImageVector
    val setLog: ImageVector
    val setKey: ImageVector
    val setNetwork: ImageVector
    val setStorage: ImageVector
    val setLanguage: ImageVector
    val setNotice: ImageVector
    val setAbout: ImageVector
    val setAi: ImageVector

    // 状态
    val stateEmpty: ImageVector
    val stateSearchEmpty: ImageVector
    val stateWarning: ImageVector
    val stateSuccess: ImageVector
    val stateLoading: ImageVector
    val stateSparkle: ImageVector
}

/**
 * Lucide 图标包：应用唯一的视觉标准实现。
 *
 * 同一语义只保留一个图标。分类图标取「语义」而非「容器」：
 * B站视频用场记板（内容创作），本地视频用胶片，两者一眼可区分。
 */
@Immutable
object LucideIconPack : IconPack {
    // ---- 主导航 ----
    override val home = Lucide.House
    override val discovery = Lucide.Compass
    override val settings = Lucide.Settings
    override val chat = Lucide.MessagesSquare

    // ---- 分类 ----
    // 命名提示：本项目锁定的 Lucide 快照里没有 file-video / file-audio，
    // filter 也已更名为 funnel，以下均为该版本真实存在的图标名。
    override val catPjm = Lucide.Lock
    override val catBiliVideos = Lucide.Clapperboard
    override val catImages = Lucide.Images
    override val catVideos = Lucide.Film
    override val catAudios = Lucide.Music
    override val catTexts = Lucide.FileText
    override val catOthers = Lucide.Folder

    // ---- 动作 ----
    override val actionShare = Lucide.Share2
    override val actionDelete = Lucide.Trash2
    override val actionSearch = Lucide.Search
    override val actionRename = Lucide.Pencil
    override val actionExport = Lucide.Download
    override val actionImport = Lucide.FolderInput
    override val actionFilter = Lucide.Funnel
    override val actionSort = Lucide.ArrowUpDown
    override val actionSelectAll = Lucide.SquareCheck
    override val actionClose = Lucide.X
    override val actionMore = Lucide.EllipsisVertical
    override val actionCopy = Lucide.Copy
    override val actionBookmark = Lucide.Bookmark
    override val actionRotate = Lucide.RotateCw
    override val actionOpen = Lucide.FolderOpen
    override val actionChevron = Lucide.ChevronRight
    override val actionSend = Lucide.Send

    override val actionImage = Lucide.Image
    override val actionNewChat = Lucide.SquarePen
    override val actionStop = Lucide.Square
    override val actionPlay = Lucide.Play
    override val actionPause = Lucide.Pause
    override val actionChevronDown = Lucide.ChevronDown
    override val actionExternalLink = Lucide.ExternalLink
    override val actionTestTube = Lucide.Stethoscope
    override val actionListPlus = Lucide.ListPlus
    override val actionTag = Lucide.Tag
    override val actionBack = Lucide.ArrowLeft
    override val actionCheck = Lucide.Check
    override val actionRadioChecked = Lucide.CircleCheck
    override val actionPlus = Lucide.Plus
    override val persona = Lucide.Theater

    // ---- 文件类型 ----
    override val fileImage = Lucide.Image
    override val fileVideo = Lucide.Video
    override val fileAudio = Lucide.AudioWaveform
    override val fileDoc = Lucide.FileText
    override val fileArchive = Lucide.FileArchive
    override val fileApk = Lucide.Package
    override val fileGeneric = Lucide.File

    // ---- 设置项 ----
    override val setTheme = Lucide.Palette
    override val setContrast = Lucide.Contrast
    override val setBackground = Lucide.Image
    override val setPermission = Lucide.ShieldCheck
    override val setData = Lucide.Database
    override val setBackup = Lucide.CloudUpload
    override val setUpdate = Lucide.RefreshCw
    override val setLog = Lucide.Bug
    override val setKey = Lucide.KeyRound
    override val setNetwork = Lucide.Wifi
    override val setStorage = Lucide.HardDrive
    override val setLanguage = Lucide.Globe
    override val setNotice = Lucide.Bell
    override val setAbout = Lucide.Info
    override val setAi = Lucide.Bot

    // ---- 状态 ----
    override val stateEmpty = Lucide.Inbox
    override val stateSearchEmpty = Lucide.SearchX
    override val stateWarning = Lucide.TriangleAlert
    override val stateSuccess = Lucide.CircleCheck
    override val stateLoading = Lucide.LoaderCircle
    override val stateSparkle = Lucide.Sparkles
}

/**
 * 取当前生效的图标包。目前恒为 [LucideIconPack]，保留为 Composable
 * 是为了将来能按主题或用户偏好切换实现。
 */
@Composable
fun rememberIconPack(): IconPack = LucideIconPack
