package com.dhhxfggg.pjm.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 全局布局令牌：**间距、圆角、内缩**的唯一出处。
 *
 * ### 为什么需要这个文件
 * 审计后发现每屏的水平内边距都不一样：
 *
 * | 页面 | 水平 padding |
 * |---|---|
 * | 主页 | 16 |
 * | 聊天 | 12 / 14 / 16 / 20 |
 * | 发现 | 5 / 8 / 13 / 24 |
 * | 媒体详情 | 6 / 12 / 14 / 16 / 20 / 28 |
 * | 模型服务 | 6 / 8 / 9 / 10 / 12 |
 * | 设置 | 12 / 16 / 20 |
 *
 * 每个数字单看都有理由（「这张卡要贴边」「那个图标要内缩」），
 * 但**放在一起就是不统一**：从主页点进设置，卡片左边缘会平移 0～8dp，
 * 标题与内容的对齐线在每屏都不一样。用户说不出哪里不对，
 * 只觉得「这个应用有点糙」——这正是「太简陋」最具体的来源之一。
 *
 * 所以把这三个维度收敛成令牌：
 *  1. [ScreenGutter] 屏幕内容区的水平内边距 —— 全应用**只有这一个值**；
 *  2. 圆角只用 [AppShapes] 里的五个档（与 Material 的 Shapes 对齐）；
 *  3. 卡片内部内缩用 [CardPadding]。
 *
 * 新增界面时引用这些常量，不要写裸数字。
 */
object PjmSpacing {
    /**
     * 屏幕内容区的水平内边距。
     *
     * 16dp 是 Material 的标准 gutter，也是主页原本的值 ——
     * 以**用得最多的那一档**为基准，改造量最小、视觉收益最大。
     */
    val ScreenGutter: Dp = 16.dp

    /**
     * 2dp：同一行内部最细的一档（标签与取值、行与行之间的贴身间隔）。
     *
     * ### 为什么补这一档
     * 全应用曾有 46 处裸写 2.dp，全部是「两个东西必须分开、但不能看出间距」的场合。
     * 没有名字时每一处都是各写各的，而这恰好是最容易被后来的改动
     * 顺手加一个 3 或 4 的地方 —— 到那时它就不再是「极细」了。
     */
    val Micro: Dp = 2.dp

    /**
     * 贴在一起的两个元素之间（图标与其角标、两行紧凑文字）。
     *
     * ### 为什么补这一档
     * 全应用 UI 里裸写的 dp 有 1110 处，频率最高的是 8dp（142 次）、16dp（109 次）、
     * 4dp（108 次）、12dp（108 次）。其中 4dp 与 8dp **一直没有具名档位**，
     * 于是每个文件各写各的，还会漂出 5/7/9/13 这些不属于任何网格的值。
     * 4dp 是整套间距的基准网格，必须有一个名字，否则「统一」只能靠自觉。
     */
    val Hair: Dp = 4.dp

    /**
     * 1dp：标题与副标题这类「两行紧贴但绝不能挨上」的间隔。
     *
     * 比 [Hair] 更小，专门用于分层文字之间。显式给值而不是靠字体自带行高：
     * 行高会随字体缩放、系统字号、中英文排版变化，一旦两行的行高之和不等于
     * 容器高度，文字就会互相盖住 —— 这正是「字压字」的典型来源。
     */
    val Hairline: Dp = 1.dp

    /** 相邻元素之间（图标与文字、chip 与 chip） */
    val Small: Dp = 8.dp

    /**
     * 10dp：介于 [Small] 与 [Normal] 之间的一档。
     *
     * ### 为什么它是具名的而不是「四舍五入到 8 或 12」
     * 全应用有 96 处裸写 10.dp，是仅次于 16 的高频值。把它归到 8 或 12 都会
     * **真的改变观感**（那是 20% 的差异，列表行距上看得出来），
     * 而保留裸数字则等于承认这一档没有名字、下次随便写。
     * 具名之后它仍然叫 10，但不再是「某个人随口写的 10」。
     */
    val Compact: Dp = 10.dp

    /** 大块之间（内容区与底栏、卡片与分组标题） */
    val Large: Dp = 20.dp

    /** 紧密相关的元素之间（图标与文字、标题与副标题） */
    val Tight: Dp = 6.dp

    /** 一般元素之间 */
    val Normal: Dp = 12.dp

    /** 14dp：介于 [Normal] 与 [ScreenGutter] 之间（卡片内的行内缩常用这一档） */
    val Roomy: Dp = 14.dp

    /** 分组之间 */
    val Section: Dp = 18.dp

    /** 24dp：面板级留白（弹窗内的大块分隔、空状态与正文之间） */
    val Panel: Dp = 24.dp

    /**
     * 卡片内部的内缩。
     *
     * 12dp 而非 16dp：卡片自己已经有 16dp 的外边距，
     * 内部再给 16dp 会让内容离屏幕边缘 32dp，手机上显得局促。
     *
     * 取值等同于 [Normal]：**同一份事实只能有一个所有者**。这里只做语义别名，
     * 不重复写一次 12.dp —— 否则有一天把卡片内缩改成 14 时，
     * 另一批同样写了 12.dp 的地方不会跟着动，而它们看起来是一回事。
     *
     * 声明在所有档位之后：Kotlin 的对象属性按书写顺序初始化，
     * 别名引用还没初始化的属性会直接编译失败。
     */
    val CardPadding: Dp = Normal

    /** 卡片之间的竖向间距（取值等同于 [Compact]） */
    val CardGap: Dp = Compact

    /**
     * 图标底的边长。
     *
     * 审计发现三处不一致：主页 46、设置 40、服务卡 42、发现页 40。
     * 单看每处都合理，但那几个页面来回切换时，图标方块会**肉眼可见地缩放**——
     * 这是「不统一」最直接的观感来源。收敛到 42dp：够大（承载 22dp 图标），
     * 又不至于把设置项的行高压到不协调。
     */
    val IconBox: Dp = 42.dp

    /**
     * 竖向混音台推子的高度。
     * 24 dB 行程（±12 dB）分配到 220dp，约 9dp/dB，手指微调 1 dB 可辨；
     * 10 列平分 1080px 屏宽时每列约 100px，推子与读屏命中区都够宽。
     */
    val MixerHeight: Dp = Dp(220f)

    /** 预设管理弹窗中自定义预设列表的最大高度。 */
    val ManagerListMaxHeight: Dp = Dp(320f)

    /**
     * 列表行的高度（设置项、服务卡、工具回执）。
     *
     * = [IconBox] + 上下各 13dp 内缩。
     */
    val ListRowHeight: Dp = 68.dp

    /**
     * 主导航卡片的高度（主页六个分类）。
     *
     * ### 为什么它比 [ListRowHeight] 高
     * 主页分类卡是**一级导航**，设置项是二级列表。两者尺寸不同是**层级**，
     * 不是不统一 —— 但两个数字必须是**具名的**，否则下一次改版又会冒出
     * 86、88、80 这些各写各的值。
     */
    val FeatureRowHeight: Dp = 84.dp
}

/**
 * 图标尺寸的四档。
 *
 * ### 为什么要具名
 * 图标大小和间距一样会「各写各的」：审计里 16/18/20/22/24/28 全都在用，
 * 同一屏的行内图标与按钮图标差 2dp，肉眼能看出来「不齐」但说不出为什么。
 * 四档对应四种现场：行内（跟文字同高）、按钮内、卡片图标底、空状态/大标题。
 */
object PjmIconSize {
    /** 跟正文同排的小图标（占位提示、状态行） */
    val Inline: Dp = 14.dp

    /**
     * 16dp：与正文严格对齐的图标（列表行首、通知条）。
     *
     * 与 [Inline] 差 2dp 而不是合并：这一档要和 16sp 的正文自然对齐，
     * 缩到 14 会让图标比文字明显小一圈。
     */
    val Text: Dp = 16.dp

    /** 按钮里的图标 */
    val Button: Dp = 18.dp

    /** 列表行 / 设置项里的图标（比按钮大半档，撑得住行高） */
    val Row: Dp = 20.dp

    /** 卡片 / 列表行图标底上的图标（配合 [PjmSpacing.IconBox]） */
    val Card: Dp = 22.dp

    /** 中号强调图标（播放器控件、媒体详情） */
    val Prominent: Dp = 24.dp

    /** 空状态、页头这类主视觉图标 */
    val Hero: Dp = 28.dp

    /** 大号展示图标（播放/暂停这类主操作、大缩略图占位） */
    val Display: Dp = 32.dp

    /** 应用列表里的应用图标（44dp 方形头像） */
    val AppIcon: Dp = 44.dp
}

/**
 * 描边宽度。
 *
 * 0.5dp 是「分隔线/卡片描边」那一档（半像素在多数密度下渲染为 1px，
 * 用来做弱分隔）；1dp 用于需要被看见的控件边界。
 */
object PjmStroke {
    val Hairline: Dp = 0.5.dp
    val Regular: Dp = 1.dp

    /**
     * 2dp：强调描边（选中态的卡片框、聚焦态）。
     *
     * 比 [Regular] 明显一档，用于「必须一眼看出被选中」的场合。
     */
    val Emphasis: Dp = 2.dp

    /**
     * 3dp：进度环的环宽。
     *
     * 它和描边是两件事：描边围住容器，环宽是图形本身的笔画。
     * 但两者都是线的粗细，归在同一个对象里比再造一个 PjmRingWidth 好。
     */
    val Ring: Dp = 3.dp
}

/**
 * 圆角令牌。
 *
 * 与 [PjmShapes]（Material 的 Shapes）保持**同一套数值**，
 * 但这里是具名的、可直接取的：`AppShapes.card` 比
 * `MaterialTheme.shapes.large` 更清楚「这是卡片的圆角」。
 *
 * 审计发现裸写的圆角值有 19 种（2/3/5/6/7/8/10/12/13/14/16/18/20/24/32/42/50…），
 * 同一屏里卡片 24、内部小卡 10、图标底 13、胶囊 50 混用。
 * 收敛成四档后，同屏最多出现三种圆角，且彼此有倍数关系。
 *
 * ### 为什么后来又补了几档
 * 只保留「四档」的写法在实践中失败了：真正写代码时，一个需要 10dp 的小按钮
 * 找不到可用的名字，于是又裸写一个 10 —— 令牌表就变成了
 * 「只在有人记得的时候才用」的装饰。
 *
 * 所以现在的原则是：**网格上有的取值都必须有名字**。收敛靠的是
 * 「同一层级必须用同一档」，而不是把不同的取值硬凑成一个 ——
 * 后者会改变视觉，且没人敢做。
 */
object AppShapes {
    /** 大卡（分类卡、设置分组、聊天气泡外层） */
    val card = RoundedCornerShape(24.dp)

    /** 卡内的小块（模型行、工具回执、内嵌面板） */
    val inner = RoundedCornerShape(14.dp)

    /** 图标底方块（主页分类、设置项、服务卡） */
    val iconBox = RoundedCornerShape(14.dp)

    /** 胶囊（选中态、标签、底栏） */
    val pill = RoundedCornerShape(percent = 50)

    /** 输入框 */
    val field = RoundedCornerShape(18.dp)

    /** 中号容器（对话框里的分区、次级面板） */
    val panel = RoundedCornerShape(16.dp)

    /** 小容器（列表行内的缩略图、标签块） */
    val item = RoundedCornerShape(12.dp)

    /** 更小的容器（行内 chip、小缩略图） */
    val chip = RoundedCornerShape(10.dp)

    /** 极小（徽标、色块） */
    val dot = RoundedCornerShape(8.dp)

    /**
     * 最细的一档：细线、竖直色条、2dp 的进度轨迹。
     *
     * 2dp 圆角几乎看不出来，它表达的不是圆角风格，而是
     * 「这个 2dp 宽的东西两端别是刀切的直角」。
     */
    val hairline = RoundedCornerShape(2.dp)

    /**
     * 气泡圆角（聊天气泡、工具回执这类「说话」的容器）。
     *
     * 取 [inner] 的同一个 14dp：气泡与卡内小块在视觉上是同一层次，
     * 圆角不一样就会显得「气泡是另一个应用画的」。
     */
    val bubble: Dp = 14.dp

    /** 气泡的尖角（贴近头像/图标那一侧），保留「从哪边说出来的」这个信息 */
    val bubbleTail: Dp = 4.dp
}

/**
 * 控件边界色：按钮/输入框/芯片/开关/复选框的轮廓都取它。
 *
 * 为什么需要独立一档见 `Color.kt` 里 `ControlOutlineLight` 的说明 ——
 * 简言之：`outline` 太灰太深（3.46:1 且中和了整套蓝色配色），
 * `outlineVariant` 太淡（1.32:1，框会看不见），中间缺一档。
 *
 * 用 `MaterialTheme.colorScheme` 取不到（它不是 Material 标准槽），
 * 所以这里按明暗直接给值。
 */
val controlOutline: Color
    @Composable
    get() = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) ControlOutlineDark else ControlOutlineLight

/**
 * 实心危险按钮的底色（红）。
 *
 * 与 [controlOutline] 同理：M3 的 `error` 是**文字色**槽（深色方案里是浅珊瑚），
 * 拿它当填充色会渲染成一块淡粉按钮。这里按明暗直接给值，见 `Color.kt` 的说明。
 */
val dangerRed: Color
    @Composable
    get() = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) DangerRedDark else DangerRedLight

/**
 * 实心危险按钮的前景色（白）。
 *
 * 固定白色：两套主题的红底都足够深，白字是唯一正确的选择
 * （浅色 6.54:1 / 深色 4.98:1）。不跟随 `onError`，理由见 [dangerRed]。
 */
val onDangerRed: Color get() = OnDangerRed

/**
 * 彩色图标底块上，图标该用什么颜色。
 *
 * ### 为什么不能一律用白
 * 图标底块是 `color → color@70%` 的渐变，70% 那端会透出页面底色。
 * 白图标压在 9 个预设色上：只有 [PresetCharcoal] 达标（9.46:1），
 * 其余 8 个在 1.06–2.70:1，其中 [PresetCloud]（近白）白图标几乎不可见（1.06:1）。
 *
 * ### 为什么不能用「亮度阈值」判断
 * 「色块亮度 > 0.5 就用深图标」是**错的**：
 * 9 个预设色里 8 个的亮度都在 0.06–0.47（高饱和色的常态），
 * 那个阈值会把 7 个本该用深图标的色块判成白色，全部不达标。
 *
 * 所以判据是**直接比两种图标色谁更清楚**，不依赖任何魔法数字：
 * 对每个色块算「白图标 / 深图标」各自的最差对比度，谁高用谁。
 * 新增预设色时自动得到正确结果。
 *
 * ### 「最差」覆盖三种落点
 * 因为色块是渐变且 70% 那端透出页面底色，深浅两套主题的底色不同：
 * 本色、本色@70% 压深色底、本色@70% 压浅色底 —— 三者取最小值。
 *
 * 图标是装饰性图形（意涵由旁边的标题承担），按 WCAG non-text 的 3:1 要求。
 * 该判据下 9 个预设色的最差组合是 3.09:1（[PresetRose]）。
 */
fun iconTintOnBlock(blockColor: Color): Color =
    if (contrastOnBlock(BlockIconDark, blockColor) > contrastOnBlock(Color.White, blockColor)) {
        BlockIconDark
    } else {
        Color.White
    }

/** 亮色底块上的深色图标。近黑蓝而不是纯黑：与整体深色调同族，不刺眼。 */
private val BlockIconDark = Color(0xFF1B2A38)

/**
 * 图标色对色块的最差对比度：取渐变两端中更不利的那一端。
 *
 * 只算色块本色与「本色@70%」两个端点 —— 渐变是线性的，
 * 对比度在两端之一取到极值，中间不会更差。
 * 用固定的两种主题底色对齐真实渲染：深色主题 #0B1420 / 浅色主题 #FBFDFF。
 */
private fun contrastOnBlock(
    icon: Color,
    blockColor: Color,
): Float {
    val start = contrastRatio(icon, blockColor)
    val fadedDark = contrastRatio(icon, blockColor.copy(alpha = 0.70f).compositeOver(DarkPageBackground))
    val fadedLight = contrastRatio(icon, blockColor.copy(alpha = 0.70f).compositeOver(LightPageBackground))
    return minOf(start, fadedDark, fadedLight)
}

/** WCAG 相对亮度对比度 */
private fun contrastRatio(
    a: Color,
    b: Color,
): Float {
    val la = a.luminance()
    val lb = b.luminance()
    val hi = maxOf(la, lb)
    val lo = minOf(la, lb)
    return (hi + 0.05f) / (lo + 0.05f)
}

/** 两套主题的页面底色，仅用于计算「半透明色块压在底上」的结果 */
private val DarkPageBackground = Color(0xFF0B1420)
private val LightPageBackground = Color(0xFFFBFDFF)
