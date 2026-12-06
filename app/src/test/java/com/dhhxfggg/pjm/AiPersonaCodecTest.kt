package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.domain.ai.AiPersonaCodec
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.PersonaComposer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 人格库的编解码与解析契约。
 *
 * ### 为什么这组断言必须有
 *
 * 人格是**用户手写的文本**，丢了没法恢复（不像开关，重新点一下就有）。
 * 而它的存储是一条 JSON —— 一处字段名写错，整本人格都会读不出来，
 * 用户看到的是「我写的人格没了」。
 *
 * 还有两条容易写错、错了却很难发现的：
 *  1. **默认指针指向不存在的人格**（删了默认那份）→ 必须落到剩下的一份，
 *     不能返回空人格（空人格 = 聊天丢掉身份约束，但界面看起来正常）；
 *  2. **一个人格都不剩** → 不能发生，否则 system prompt 里什么都没有。
 */
class AiPersonaCodecTest {
    private val a =
        AiPersona(
            id = "a",
            name = "简洁助手",
            persona = "简短直接，不要客套话",
            hardRules = listOf("不要建议删除文件", "不要编造"),
        )
    private val b = AiPersona(id = "b", name = "话痨", persona = "多举例子")

    @Test
    fun encodeDecode_roundTripsAllFields() {
        val book = AiPersonaBook(personas = listOf(a, b), defaultId = "b")
        val decoded = AiPersonaCodec.decode(AiPersonaCodec.encode(book))
        assertEquals(listOf("a", "b"), decoded.personas.map { it.id })
        assertEquals("b", decoded.defaultId)
        val first = decoded.personas[0]
        assertEquals("简洁助手", first.name)
        assertEquals("简短直接，不要客套话", first.persona)
        assertEquals(listOf("不要建议删除文件", "不要编造"), first.hardRules)
    }

    @Test
    fun resolve_usesOverrideFirst() {
        val book = AiPersonaBook(personas = listOf(a, b), defaultId = "a")
        assertEquals("a", book.resolve(null).id)
        assertEquals("b", book.resolve("b").id)
    }

    @Test
    fun resolve_unknownOverrideFallsBackToDefault() {
        // 会话指定的人格被用户删掉了 —— 不能返回一份空人格：
        // 那等于悄悄丢掉说话风格约束，而界面上没有任何异常迹象。
        val book = AiPersonaBook(personas = listOf(a, b), defaultId = "b")
        assertEquals("b", book.resolve("deleted-id").id)
    }

    @Test
    fun resolve_danglingDefaultFallsBackToFirst() {
        val book = AiPersonaBook(personas = listOf(a, b), defaultId = "gone")
        assertEquals("a", book.resolve(null).id)
    }

    @Test
    fun decode_danglingDefaultIsRepaired() {
        // 手改坏文件、或从旧版本升上来：默认指针指向不存在的人格。
        val raw = """{"defaultId":"ghost","personas":[{"id":"a","name":"A"}]}"""
        assertEquals("a", AiPersonaCodec.decode(raw).defaultId)
    }

    @Test
    fun decode_skipsBadEntryButKeepsGoodOnes() {
        // 一个条目坏了不能连累整本 —— 否则用户丢掉全部人格。
        val raw =
            """{"defaultId":"a","personas":[""" +
                """{"id":"a","name":"好的"},""" +
                """{"name":"没有 id 的坏条目"},""" +
                """{"id":"c"}]}"""
        val book = AiPersonaCodec.decode(raw)
        assertEquals(listOf("a", "c"), book.personas.map { it.id })
    }

    @Test
    fun decode_garbageFallsBackToInitial() {
        listOf("", "[]", "null", "not json", """{"personas":[]}""").forEach { raw ->
            val book = AiPersonaCodec.decode(raw)
            // 无论如何都要有一份可用人格：空本会让 system prompt 没有身份。
            assertTrue("坏输入「$raw」必须退回出厂人格", book.personas.isNotEmpty())
        }
    }

    @Test
    fun fromLegacy_migratesSinglePersona() {
        // v1 只有一份人格 —— 迁进人格库后用户写的字一个都不能丢。
        val book = AiPersonaCodec.fromLegacy(persona = "简短直接", rules = "规则一\n规则二")
        assertEquals(1, book.personas.size)
        assertEquals("简短直接", book.personas[0].persona)
        assertEquals(listOf("规则一", "规则二"), book.personas[0].hardRules)
        assertEquals(AiPersona.DEFAULT_ID, book.defaultId)
    }

    @Test
    fun fromLegacy_emptyYieldsInitial() {
        assertEquals(AiPersonaBook.INITIAL, AiPersonaCodec.fromLegacy("", ""))
        assertEquals(AiPersonaBook.INITIAL, AiPersonaCodec.fromLegacy("   ", "\n\n"))
    }

    @Test
    fun initial_hasExactlyOneUsablePersona() {
        val book = AiPersonaBook.INITIAL
        assertEquals(1, book.personas.size)
        assertEquals(AiPersona.DEFAULT_ID, book.defaultId)
        // 出厂人格是空白但有 id：界面上它就是「未命名」那一份。
        assertTrue(book.personas[0].isBlank)
    }

    @Test
    fun find_returnsNullForMissing() {
        val book = AiPersonaBook(personas = listOf(a))
        assertEquals(a, book.find("a"))
        assertNull(book.find("nope"))
        assertNull(book.find(null))
    }

    @Test
    fun isBlank_ignoresWhitespaceOnlyPersona() {
        assertTrue(AiPersona(id = "x", persona = "   ").isBlank)
        assertFalse(AiPersona(id = "x", hardRules = listOf("r")).isBlank)
    }
}

/**
 * 人格存储的**写回基准**契约。
 *
 * ### 这条测试为什么必须有（它是真 bug 换来的）
 * 曾经在设备上验证时发现磁盘里两份人格凭空少了一份：Writer 还在，
 * 「未命名」没了。查下来是写操作拿「界面内存状态」当基准再整本写回 ——
 * 而内存状态的初始值是**出厂那一本，只有 1 份**，`refresh()` 又是异步的。
 * 只要它在刷新完成前发生一次写，磁盘上的其余人格就被整本覆盖。
 *
 * 所以现在所有写操作都走 `mutate`（在 `dataStore.edit` 事务里读最新值再变换）。
 * 这组测试钉住的就是「多次写不互相吞掉」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AiPersonaStoreMutationTest {
    private lateinit var store: AiPersonaStore

    @Before
    fun setUp() {
        store = AiPersonaStore(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun mutate_keepsExistingPersonas_whenBaseWouldBeStale() =
        runBlocking {
            // 先落两份（模拟「磁盘上本来就有用户的人格」）
            store.mutate { current ->
                current.copy(
                    personas =
                        listOf(
                            AiPersona(id = "a", name = "Writer"),
                            AiPersona(id = "b", name = "未命名"),
                        ),
                    defaultId = "a",
                )
            }

            // 再追加一份：变换拿到的必须是**磁盘上的两份**，
            // 而不是某个只有 1 份的旧快照。
            val next = store.mutate { current -> current.copy(personas = current.personas + AiPersona(id = "c")) }

            assertEquals(listOf("a", "b", "c"), next.personas.map { it.id })
            // 重新读一遍也必须是三份（确认真的落盘，不只是返回值对）
            assertEquals(listOf("a", "b", "c"), store.load().personas.map { it.id })
        }

    @Test
    fun mutate_sequentialAdds_doNotLoseEarlierOnes() =
        runBlocking {
            store.mutate { AiPersonaBook.INITIAL }
            repeat(3) { i ->
                store.mutate { current -> current.copy(personas = current.personas + AiPersona(id = "p$i")) }
            }
            val ids = store.load().personas.map { it.id }
            // 出厂那份 + 三次追加，一个都不能少
            assertEquals(4, ids.size)
            assertTrue(ids.containsAll(listOf("p0", "p1", "p2")))
        }

    @Test
    fun mutate_preservesEditedFieldsOfOtherPersonas() =
        runBlocking {
            store.mutate { current ->
                current.copy(
                    personas =
                        listOf(
                            AiPersona(id = "a", name = "Writer", persona = "简短"),
                            AiPersona(id = "b", name = "长文"),
                        ),
                    defaultId = "a",
                )
            }
            // 只改 b 的名字，a 的正文与默认指针都不能被动到
            store.mutate { current ->
                current.copy(
                    personas = current.personas.map { if (it.id == "b") it.copy(name = "长文改") else it },
                )
            }
            val book = store.load()
            assertEquals("Writer", book.find("a")!!.name)
            assertEquals("简短", book.find("a")!!.persona)
            assertEquals("长文改", book.find("b")!!.name)
            assertEquals("a", book.defaultId)
        }

    @Test
    fun mutate_canDeleteDownToOne() =
        runBlocking {
            store.mutate { current ->
                current.copy(
                    personas = listOf(AiPersona(id = "a"), AiPersona(id = "b")),
                    defaultId = "a",
                )
            }
            // 删掉默认那份：指针必须落到剩下的第一份，不留悬空指针
            val next =
                store.mutate { current ->
                    val remaining = current.personas.filterNot { it.id == "a" }
                    current.copy(personas = remaining, defaultId = remaining.first().id)
                }
            assertEquals(listOf("b"), next.personas.map { it.id })
            assertEquals("b", next.defaultId)
        }
}

/**
 * 多份人格下的 system prompt 拼装。
 *
 * 与单人格时代是同一条契约：**硬规则必须排在人格之后**（越靠后越被遵守），
 * 且规则要明说「优先于风格」。换成多份人格只改「用哪一份」，不改拼法。
 */
class PersonaComposerMultiTest {
    @Test
    fun composedFromSelectedPersona_onlyContainsThatPersona() {
        val a = AiPersona(id = "a", persona = "简短直接", hardRules = listOf("规则甲"))
        val b = AiPersona(id = "b", persona = "多举例子", hardRules = listOf("规则乙"))
        val book = AiPersonaBook(personas = listOf(a, b), defaultId = "a")

        val fromB = PersonaComposer.compose("基础指令", book.resolve("b"))
        assertTrue(fromB.contains("多举例子"))
        assertFalse("必须只用选中的那一份，不能把别人的规则也塞进去", fromB.contains("规则甲"))
        assertTrue(fromB.contains("规则乙"))
    }

    @Test
    fun rulesStillComeAfterPersona() {
        val persona = AiPersona(id = "a", persona = "话少", hardRules = listOf("不要删除"))
        val composed = PersonaComposer.compose("基础指令", persona)
        assertTrue(composed.indexOf("不要删除") > composed.indexOf("话少"))
    }
}

/**
 * 「新建人格」的复用规则。
 *
 * ### 为什么这条要单独测
 * 「新建 → 什么都没写 → 返回」是最常见的误操作（只是想看看这页有什么）。
 * 每次都真的追加，列表里就会堆起一串一模一样的「未命名」——
 * 实测连点两次就出现了两条空人格，用户既分不清，删起来还要逐条确认。
 *
 * 所以已经有空白人格时直接复用它。但**只填了名字的人不算空白** ——
 * 那是打算用的，复用等于把两份意图合并成一份。
 */
class AiPersonaBlankReuseTest {
    private fun reusablePersonaOf(personas: List<AiPersona>): AiPersona? = personas.firstOrNull { it.isBlank && it.name.isBlank() }

    @Test
    fun blankPersona_isReused() {
        val existing = listOf(AiPersona(id = "x"), AiPersona(id = "y", name = "Writer"))
        assertEquals("x", reusablePersonaOf(existing)?.id)
    }

    @Test
    fun namedButEmptyPersona_isNotReused() {
        // 只填了名字、还没写风格：这是「我打算用它」，不能再往里塞第二个空白。
        val existing = listOf(AiPersona(id = "x", name = "简洁"))
        assertNull(reusablePersonaOf(existing))
    }

    @Test
    fun nonBlankPersona_isNotReused() {
        val existing = listOf(AiPersona(id = "x", persona = "简短直接"))
        assertNull(reusablePersonaOf(existing))
    }

    @Test
    fun allFilled_listHasNoReusableSlot() {
        val existing =
            listOf(
                AiPersona(id = "a", name = "A", persona = "简短"),
                AiPersona(id = "b", name = "B", hardRules = listOf("不要删除")),
            )
        assertNull(reusablePersonaOf(existing))
    }
}
