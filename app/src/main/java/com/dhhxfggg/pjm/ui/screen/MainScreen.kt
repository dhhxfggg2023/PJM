package com.dhhxfggg.pjm.ui.screen

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import com.composables.icons.lucide.HardDrive
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.*
import com.dhhxfggg.pjm.ui.component.BackupReminderBanner
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetAmber
import com.dhhxfggg.pjm.ui.theme.PresetBiliPink
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue
import com.dhhxfggg.pjm.ui.theme.PresetForest
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.PresetRose
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.MainViewModel
import java.io.File

/**
 * 应用主入口：展示资源柜总览与各分类入口。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    mainViewModel: MainViewModel = hiltViewModel(),
    onNavigateToCategory: (String) -> Unit,
    onOpenHeatmap: () -> Unit = {},
    onOpenBackup: () -> Unit = {},
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()

    val iconPack = rememberIconPack()

    // 卡片底色。
    //
    // 0.82 是「玻璃质感」与「文字可读」之间偏可读的一档：更低会让卡片与背景糊在一起。
    // 但卡片上还有一层封面图充当底纹，两者叠起来会把底色拉向图片的亮度 ——
    // 浅色封面（白底截图、彩色海报）会把标题压得发灰。
    //
    // 上一轮把封面压到 0.30、遮罩提到 0.92 来「保证对比度」，结果是**封面几乎看不见了**：
    // 分类卡只剩一块纯色，用户认不出哪个分类里有什么。真正该保证的是**文字区**的对比度，
    // 而不是把整张封面压平。
    //
    // 现在：封面回到 0.72（看得出是什么图），遮罩改成左侧 0.70 → 右侧 0.30 的强梯度 ——
    // 文字全在左侧，那里遮盖够；右侧露出更多封面色，卡片才有「内容感」。
    val glassColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f)
    val glassBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)

    Scaffold(
        containerColor = Color.Transparent,
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = PjmSpacing.ScreenGutter)
                    .verticalScroll(rememberScrollState()),
        ) {
            Spacer(modifier = Modifier.height(PjmSpacing.ScreenGutter))
            Text(
                text = stringResource(R.string.main_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(PjmSpacing.ScreenGutter))
            BackupReminderBanner(onGoToBackup = onOpenBackup)
            Spacer(modifier = Modifier.height(PjmSpacing.ScreenGutter))

            StorageUsageModule(
                totalSize = uiState.totalCabinetSize,
                categorySizes = uiState.categorySizes,
                glassColor = glassColor,
                glassBorderColor = glassBorderColor,
                iconPack = iconPack,
                onLongPress = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onOpenHeatmap()
                },
                onRefresh = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    CabinetManager.triggerRefresh()
                    mainViewModel.refreshCovers()
                },
            )

            Spacer(modifier = Modifier.height(PjmSpacing.ScreenGutter))

            CabinetManager.CATEGORIES.forEach { category ->
                val categoryInfo = getCategoryInfo(category, iconPack)
                val (displayName, icon, color) = categoryInfo

                val count = uiState.categoryCounts[category] ?: 0
                val coverFile =
                    remember(uiState.categoryCovers[category]) {
                        uiState.categoryCovers[category]?.let { CabinetManager.getFileFromEntity(context, it) }
                    }

                CabinetCategoryCard(
                    name = displayName,
                    icon = icon,
                    count = count,
                    sizeText = uiState.categorySizes[category]?.let { FileUtils.formatFileSize(it) }.orEmpty(),
                    latestFile = coverFile,
                    glassColor = glassColor,
                    glassBorderColor = glassBorderColor,
                    accentColor = color,
                    chevron = iconPack.actionChevron,
                    onClick = { onNavigateToCategory(category) },
                )
                Spacer(modifier = Modifier.height(PjmSpacing.Normal))
            }

            // 末尾留白只需让最后一张卡片能滚出渐隐区、停在底栏上沿之上。
            //
            // ### 为什么不能把 bottomPadding 也算进来
            // 底栏自己是 `navigationBarsPadding()` 的 —— 系统导航条那一段它**内部**已经让出来了。
            // 这里再加一次 bottomPadding 就是**重复计算**：多留出一整条系统导航条的高度，
            // 滚到底时最后一张卡片被推到离底栏很远的地方，中间空出一大块。
            //
            // 所以只留「底栏内容高 + 上下留白 + 渐隐高度」，再补 16dp 呼吸空间。
            Spacer(
                Modifier.height(
                    com.dhhxfggg.pjm.ui.component.BottomNavBarContentHeight +
                        com.dhhxfggg.pjm.ui.component.BottomNavBarVerticalPadding * 2 +
                        com.dhhxfggg.pjm.ui.component.BottomNavBarTopFade +
                        16.dp,
                ),
            )
        }
    }
}

@Composable
fun getCategoryInfo(
    category: String,
    iconPack: com.dhhxfggg.pjm.ui.theme.IconPack,
): Triple<String, ImageVector, Color> {
    val primaryColor = MaterialTheme.colorScheme.primary
    return when (category) {
        CabinetManager.CAT_PJM -> Triple(stringResource(R.string.cat_pjm_display), iconPack.catPjm, primaryColor)
        CabinetManager.CAT_BILI_VIDEOS -> Triple(stringResource(R.string.mode_bili_videos), iconPack.catBiliVideos, PresetBiliPink)
        CabinetManager.CAT_IMAGES -> Triple(stringResource(R.string.cat_images_display), iconPack.catImages, PresetForest)
        CabinetManager.CAT_VIDEOS -> Triple(stringResource(R.string.cat_videos_display), iconPack.catVideos, PresetAmber)
        // 音频库用淡紫而不是 PresetRose(#FF6B9C)：后者与 B站视频的 PresetBiliPink(#FB7299)
        // 几乎同色，两张分类卡并排时会像重复的分类。这样六个分类颜色才能完全区分。
        CabinetManager.CAT_AUDIOS -> Triple(stringResource(R.string.cat_audios_display), iconPack.catAudios, PresetLavender)
        CabinetManager.CAT_TEXTS -> Triple(stringResource(R.string.cat_texts_display), iconPack.catTexts, PresetRose)
        else -> Triple(stringResource(R.string.cat_others_display), iconPack.catOthers, PresetDustyBlue)
    }
}

/**
 * 按分类展示存储占用概览。
 */
@Composable
fun StorageUsageModule(
    totalSize: Long,
    categorySizes: Map<String, Long>,
    glassColor: Color,
    glassBorderColor: Color,
    iconPack: com.dhhxfggg.pjm.ui.theme.IconPack,
    onRefresh: () -> Unit,
    onLongPress: () -> Unit = {},
) {
    Card(
        modifier =
            Modifier
                .fillMaxWidth()
                // 长按波纹默认画成矩形，盖在圆角 Card 上就露出四个方角。
                // 先按 Card 的圆角裁剪，交互反馈才和卡片外形一致。
                .clip(MaterialTheme.shapes.medium)
                .combinedClickable(onClick = onRefresh, onLongClick = onLongPress),
        colors = CardDefaults.cardColors(containerColor = glassColor),
        border = androidx.compose.foundation.BorderStroke(0.5.dp, glassBorderColor),
    ) {
        Column(modifier = Modifier.padding(PjmSpacing.ScreenGutter)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Lucide.HardDrive, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(PjmSpacing.Small))
                Text(stringResource(R.string.label_cabinet_usage), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text(FileUtils.formatFileSize(totalSize), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
            }

            Spacer(Modifier.height(PjmSpacing.Normal))

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(PjmSpacing.Small)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.1f)),
            ) {
                Row(modifier = Modifier.fillMaxSize()) {
                    CabinetManager.CATEGORIES.forEach { category ->
                        val size = categorySizes[category] ?: 0L
                        if (size > 0 && totalSize > 0) {
                            val weight = size.toFloat() / totalSize
                            val categoryInfo = getCategoryInfo(category, iconPack)
                            val color = categoryInfo.third

                            // animateFloatAsState 必须按分类 key()：写在 forEach 里时，分类从
                            // 「0 个非空」变成「1 个非空」会复用同一个动画槽位，
                            // 前一分类的动画状态被后一分类继承，权重出现错位。
                            key(category) {
                                val animatedWeight by animateFloatAsState(
                                    targetValue = weight,
                                    animationSpec = spring(stiffness = Spring.StiffnessLow),
                                    label = "weight_$category",
                                )

                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxHeight()
                                            .weight(animatedWeight.coerceAtLeast(0.001f))
                                            .background(color),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(PjmSpacing.Normal))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Normal),
                verticalArrangement = Arrangement.spacedBy(PjmSpacing.Hair),
            ) {
                CabinetManager.CATEGORIES.forEach { category ->
                    val size = categorySizes[category] ?: 0L
                    if (size > 0) {
                        val categoryInfo = getCategoryInfo(category, iconPack)
                        val name = categoryInfo.first
                        val color = categoryInfo.third
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
                            Spacer(Modifier.width(PjmSpacing.Hair))
                            Text(
                                text = "$name ${FileUtils.formatFileSize(size)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRow(
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable () -> Unit,
) {
    androidx.compose.foundation.layout.FlowRow(
        modifier = modifier,
        horizontalArrangement = horizontalArrangement,
        verticalArrangement = verticalArrangement,
        content = { content() },
    )
}

/**
 * 分类卡片。
 *
 * 图标底用「主色渐变实心块 + 白色图标」，右侧带箭头，副标题同时给出文件数与占用体积，
 * 三者共同给出「可点击 → 进入分类」的引导，避免变成一块静态色块。
 */
@Composable
fun CabinetCategoryCard(
    name: String,
    icon: ImageVector,
    count: Int,
    sizeText: String,
    latestFile: File?,
    glassColor: Color,
    glassBorderColor: Color,
    accentColor: Color,
    chevron: ImageVector,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().height(PjmSpacing.FeatureRowHeight),
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = glassColor),
        border = androidx.compose.foundation.BorderStroke(0.5.dp, glassBorderColor),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 不在组合期做 latestFile.exists()：滚动与重组时每次都会碰磁盘。
            // 文件被删或不可读时交给 Coil 的 error 分支，封面不显示、由图标兜底。
            if (latestFile != null &&
                (FileUtils.isImageFile(latestFile.name) || FileUtils.isVideoFile(latestFile.name))
            ) {
                // 用 remember 缓存 ImageRequest，避免每次重组重建；
                // 同时用 .size(400x400) 限制解码尺寸，避免按原图解码带来 OOM 风险。
                val context = LocalContext.current
                val coverRequest =
                    remember(latestFile, context) {
                        ImageRequest
                            .Builder(context)
                            .data(latestFile)
                            .decoderFactory(VideoFrameDecoder.Factory())
                            .size(400, 400)
                            .crossfade(enable = true)
                            .build()
                    }
                // 封面**只占右侧**：从 42% 处裁剪到右边，左侧文字区完全不铺图。
                //
                // 真机（Pixel_6）：用户自己的截图/海报里常带大字，
                // 只要铺到文字区就会和分类标题叠在一起 —— 加了 0.88 的遮罩
                // 仍会透出「BIN / PREVIEW」这类白色大字。与其不断加遮罩
                // （加到最后封面就看不见了，等于回到纯色卡），不如干脆
                // **在布局上隔离**：左边纯文字、右边纯封面，互不干扰。
                Box(
                    modifier =
                        Modifier
                            .matchParentSize()
                            .clip(AppShapes.card),
                ) {
                    AsyncImage(
                        model = coverRequest,
                        contentDescription = null,
                        // 只显示右侧 58%，贴右对齐：左侧 42% 完全不放封面。
                        modifier =
                            Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(0.58f)
                                .align(Alignment.CenterEnd)
                                .alpha(0.85f),
                        contentScale = ContentScale.Crop,
                    )
                }
                // 左侧文字区：一层从 1.0 到 0 的遮罩，保证任何封面色都透不过来。
                // 右侧封面区保留 0.15 的轻微压暗，让图片与卡片底色更融合。
                Box(
                    modifier =
                        Modifier
                            .matchParentSize()
                            .background(
                                Brush.horizontalGradient(
                                    0f to MaterialTheme.colorScheme.surface,
                                    0.42f to MaterialTheme.colorScheme.surface,
                                    0.58f to MaterialTheme.colorScheme.surface.copy(alpha = 0.15f),
                                    1f to Color.Transparent,
                                ),
                            ),
                )
            }
            Row(
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter).fillMaxHeight(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 彩色渐变图标底配白色图标：比淡色底更有分量，六个分类也能一眼区分
                Box(
                    modifier =
                        Modifier
                            .size(PjmSpacing.IconBox)
                            .clip(AppShapes.iconBox)
                            .background(
                                Brush.linearGradient(
                                    listOf(accentColor, accentColor.copy(alpha = 0.70f)),
                                ),
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(PjmSpacing.Roomy))
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(PjmSpacing.Micro))
                    val countLabel = stringResource(R.string.label_category_count, count)
                    Text(
                        text = if (sizeText.isNotEmpty()) "$countLabel · $sizeText" else countLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = chevron,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
