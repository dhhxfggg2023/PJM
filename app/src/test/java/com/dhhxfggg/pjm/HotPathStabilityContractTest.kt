package com.dhhxfggg.pjm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiProviderPresets
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.domain.ai.ChatAttachment
import com.dhhxfggg.pjm.ui.screen.aiproviders.ProviderListPage
import com.dhhxfggg.pjm.ui.screen.chat.PendingAttachment
import com.dhhxfggg.pjm.ui.screen.viewer.fileItemClickAction
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.LucideIconPack
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

/**
 * O11 高热路径 Composable 参数的稳定性契约。
 *
 * 为什么不用 JVM `isAnnotationPresent(Immutable)`：
 * `@Immutable` 的 retention 是 `AnnotationRetention.BINARY`，只写进 `.class` 文件的
 * RuntimeInvisibleAnnotations 属性，运行期反射 API 读不到。
 * 这里直接读类加载器里的 `.class` 字节并查找类型描述符
 * `Landroidx/compose/runtime/Immutable;` —— 它同时证明了两件事：
 * 1. 源码里确实标了 `@Immutable`（KDoc 注释不会产生这条字节码常量池项）；
 * 2. Compose 编译器看得到它，会把参数标成 `stable`（运行时走 `===` 快路径）。
 *
 * 另外强制「标了 `@Immutable` 的类，实例字段必须全是 final」：
 * 把内部可变的类标成不可变会让界面停在旧值，比多重画几次严重得多。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class HotPathStabilityContractTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun assertBytecodeImmutable(cls: Class<*>) {
        val resource = cls.name.replace('.', '/') + ".class"
        val bytes =
            checkNotNull(cls.getResourceAsStream("/$resource")) { "找不到类文件 $resource" }
                .use { it.readBytes() }
        val ascii = String(bytes, Charsets.ISO_8859_1)
        assertTrue(
            "${cls.simpleName} 必须在编译产物里带 @Immutable（请检查源码类声明上的注解）",
            ascii.contains("Landroidx/compose/runtime/Immutable;"),
        )
        val mutableFields =
            cls.declaredFields.filter { field ->
                !Modifier.isStatic(field.modifiers) && !Modifier.isFinal(field.modifiers)
            }
        assertTrue(
            "${cls.simpleName} 标了 @Immutable 却含非 final 字段：$mutableFields（界面会不刷新）",
            mutableFields.isEmpty(),
        )
    }

    @Test
    fun providerAndModelClassesAreBytecodeImmutable() {
        assertBytecodeImmutable(AiProviderProfile::class.java)
        assertBytecodeImmutable(AiModelEntry::class.java)
    }

    @Test
    fun chatBubbleAndFooterModelsAreBytecodeImmutable() {
        assertBytecodeImmutable(ChatMessageEntity::class.java)
        assertBytecodeImmutable(AiTokenUsage::class.java)
    }

    @Test
    fun sharedIconPackAndPendingAttachmentAreBytecodeImmutable() {
        assertBytecodeImmutable(IconPack::class.java)
        assertBytecodeImmutable(LucideIconPack::class.java)
        assertBytecodeImmutable(PendingAttachment::class.java)
    }

    @Test
    fun immutableAnnotationsAreBackedByValueEquality() {
        val preset = AiProviderPresets.all.first().toProfile("p1")
        val a = preset.copy(models = listOf(AiModelEntry(id = "m1")), name = "甲")
        val b = preset.copy(models = listOf(AiModelEntry(id = "m1")), name = "甲")
        assertEquals(a, b)
        assertEquals("hashCode 必须与 equals 一致", a.hashCode(), b.hashCode())
        assertNotEquals(a, b.copy(name = "乙"))
        assertNotEquals(a, b.copy(enabled = false))
        assertNotEquals(a, b.copy(currentModelId = "m2"))
        assertNotEquals(a, b.copy(baseUrl = "https://other.example"))
        assertNotEquals(a, b.copy(models = listOf(AiModelEntry(id = "m2"))))
        assertNotEquals(
            AiModelEntry(id = "m"),
            AiModelEntry(id = "m", supportedEfforts = listOf(AiReasoningEffort.LOW)),
        )
        assertEquals(a.models, a.copy(enabled = false).models)
        assertNotEquals(a.models.first(), AiModelEntry(id = "m1", reasoningEffort = AiReasoningEffort.HIGH))

        val msg =
            ChatMessageEntity(
                id = 1L,
                sessionId = "s1",
                role = "user",
                content = "hi",
                createdAt = 10L,
            )
        assertEquals(msg, msg.copy())
        assertNotEquals(msg, msg.copy(content = "hello"))
        assertEquals(AiTokenUsage(promptTokens = 10, cachedTokens = 4), AiTokenUsage(promptTokens = 10, cachedTokens = 4))
        assertNotEquals(AiTokenUsage(promptTokens = 10), AiTokenUsage(promptTokens = 11))

        val pending =
            PendingAttachment(
                key = 1L,
                name = "a.png",
                kind = ChatAttachment.Kind.Image,
                size = 100L,
            )
        assertEquals(pending, pending.copy())
        assertNotEquals(pending, pending.copy(name = "b.png"))
        assertEquals(IconPack::class.java, LucideIconPack::class.java.interfaces.first())
    }

    @Test
    fun providerCardClickUsesLatestProfileNotStaleCapture() {
        val original =
            AiProviderPresets.all
                .first()
                .toProfile("p1")
                .copy(name = "旧名字")
        var profiles by mutableStateOf(listOf(original))
        var openedName: String? = null
        var activatedId: String? = null
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                ProviderListPage(
                    profiles = profiles,
                    activeId = null,
                    hasKeyOf = emptyMap(),
                    onAdd = {},
                    onOpen = { openedName = it.name },
                    onSetActive = { activatedId = it.id },
                )
            }
        }
        composeRule.runOnIdle {
            profiles = listOf(original.copy(name = "新名字"))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("新名字").performClick()
        composeRule.runOnIdle {
            assertEquals("点击卡片必须拿到最新档案，不能拿到 remember 捕获的旧 profile", "新名字", openedName)
        }
    }

    @Test
    fun fileItemClickActionRoutesByLatestBatchModeAndType() {
        val events = mutableListOf<String>()
        var batch = false
        val action =
            fileItemClickAction(
                isBatchMode = { batch },
                onToggleSelection = { events += "toggle:${it.relativePath}" },
                onShowDetails = { events += "details:${it.relativePath}" },
                onOpenMedia = { events += "media:$it" },
                onOpenExternal = { events += "external:${it.relativePath}" },
            )

        fun entity(
            path: String,
            ext: String,
            image: Boolean = false,
        ) = FileEntity(
            id = 1,
            relativePath = path,
            name = path,
            size = 1,
            category = "others",
            lastModified = 1,
            isImage = image,
            extension = ext,
            contentHash = null,
            importedAt = 1,
        )
        action(entity("a.png", "png", image = true))
        action(entity("b.pjm", "pjm"))
        action(entity("c.bin", "bin"))
        batch = true
        action(entity("a.png", "png", image = true))
        assertEquals(
            listOf("media:a.png", "details:b.pjm", "external:c.bin", "toggle:a.png"),
            events,
        )
    }

    @Test
    fun rememberedFileItemCallbackKeepsIdentityButReadsLatestMode() {
        val events = mutableListOf<String>()
        var batch by mutableStateOf(false)
        val seen = mutableListOf<(FileEntity) -> Unit>()
        val e =
            FileEntity(
                id = 1,
                relativePath = "a.png",
                name = "a.png",
                size = 1,
                category = "images",
                lastModified = 1,
                isImage = true,
                extension = "png",
                contentHash = null,
                importedAt = 1,
            )
        composeRule.setContent {
            val cb =
                remember {
                    fileItemClickAction(
                        isBatchMode = { batch },
                        onToggleSelection = { events += "toggle:" + it.relativePath },
                        onShowDetails = { events += "details:" + it.relativePath },
                        onOpenMedia = { events += "media:$it" },
                        onOpenExternal = { events += "external:" + it.relativePath },
                    )
                }
            // 每次重组都重跑一次 remember{}，验证闭包身份恒定
            seen += cb
        }
        composeRule.runOnIdle { batch = true }
        composeRule.runOnIdle {
            val first = seen.first()
            assertTrue("remember 后的回调在所有重组间必须是同一实例", seen.all { it === first })
            first(e)
            assertEquals("引用不变但行为必须读到最新 batch=true", listOf("toggle:a.png"), events)
        }
    }
}
