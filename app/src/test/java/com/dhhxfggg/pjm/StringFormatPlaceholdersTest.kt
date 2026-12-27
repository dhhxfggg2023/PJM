package com.dhhxfggg.pjm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 文案占位符的静态校验。
 *
 * ### 为什么这组断言必须有
 * 真机日志里出现过 `java.util.MissingFormatArgumentException: Format specifier '%2$s'`，
 * 崩在 `SettingsSections.MainCategoryList` 里的一次 `stringResource(...)` ——
 * 一条**文案**把整个应用弄崩了。
 *
 * 原因很朴素：`getString(id, arg)` 的参数个数必须覆盖该字符串里引用的最高编号占位符。
 * 少传一个就是普通 `IllegalArgumentException`，在 Compose 的组合里抛出 =
 * 未捕获异常 = 闪退。而这类错误**编译器完全不查**，代码评审也极容易看漏
 * （`%1$s, %2$d` 里少一个参数，肉眼上看不出区别）。
 *
 * 所以把它变成一条测试：扫描两个语言目录里的全部字符串，检查
 *  1. 占位符编号从 1 开始**连续**（`%1$s` + `%3$s` 这种跳号必然意味着少传参数）；
 *  2. 同一条文案在 zh / en 两侧的占位符**完全一致**（翻译时漏掉一个 %2$s，
 *     英文界面下就崩，而中文界面永远不复现）。
 *
 * ### 为什么直接读 XML 而不是反射 R
 * 单元测试跑在 JVM 上，`R.string.xxx` 只是一堆 int，拿不到内容；
 * 而 `resources.getString` 又只能看到 Runtime 里已合并的那一份。
 * 直接解析源文件能同时看到两个语言目录，正是这里要比较的对象。
 */
class StringFormatPlaceholdersTest {
    private val resDir = File("src/main/res")

    @Test
    fun resourcesDirectoryIsReadable() {
        // 先确认测试确实找到了资源目录：找不到就静默通过是最糟的假绿。
        assertTrue("找不到资源目录: ${resDir.absolutePath}", resDir.isDirectory)
    }

    @Test
    fun placeholdersAreContiguousFromOne() {
        val violations = mutableListOf<String>()
        readStrings(defaultDir()).forEach { (name, text) ->
            val indices = placeholderIndices(text)
            if (indices.isEmpty()) return@forEach
            val expected = (1..indices.size).toList()
            if (indices != expected) {
                violations += "$name: 占位符 [$indices]，应为 $expected —— 文案为「$text」"
            }
        }
        assertEquals("占位符编号必须从 1 连续（跳号说明少传参数，会 MissingFormatArgumentException）", emptyList<String>(), violations)
    }

    @Test
    fun placeholdersMatchAcrossLocales() {
        val zh = readStrings(defaultDir())
        val en = readStrings(File(resDir, "values-en"))
        val violations = mutableListOf<String>()
        // 只比较**两边都存在**的键：某个键只在一边存在属于「漏翻译」，
        // 那是另一类问题（由 key 数量一致性守着），不该混进这条断言。
        zh.keys.intersect(en.keys).forEach { name ->
            val a = placeholderIndices(zh.getValue(name))
            val b = placeholderIndices(en.getValue(name))
            if (a != b) {
                violations += "$name: zh 用 $a，en 用 $b —— 翻译时占位符不一致，另一语言下会崩"
            }
        }
        assertEquals(emptyList<String>(), violations)
    }

    @Test
    fun bothLocalesHaveSameKeyCount() {
        // 两个语言文件的键必须一一对应：少一条就是漏翻译，界面上会出现空字符串。
        val zh = readStrings(defaultDir()).keys
        val en = readStrings(File(resDir, "values-en")).keys
        assertEquals("values 与 values-en 的 string 数量必须一致", zh.size, en.size)
        assertEquals("只在 values 里有（缺英文）", emptySet<String>(), zh - en)
        assertEquals("只在 values-en 里有（缺中文）", emptySet<String>(), en - zh)
    }

    @Test
    fun contextBudgetDescriptionResolvesModeLabelInsteadOfShowingResourceId() {
        val source = File("src/main/java/com/dhhxfggg/pjm/ui/screen/AiContextBudgetSettings.kt").readText(Charsets.UTF_8)
        assertTrue(
            "上下文预算摘要的 %1\$s 必须传解析后的字符串，不能把 modeLabel 的 Int 资源 ID 直接传进去（会显示 2131624058）",
            source.contains("stringResource(R.string.ai_hub_context_budget_desc, stringResource(modeLabel(mode)))"),
        )
    }

    private fun defaultDir(): File = File(resDir, "values")

    /**
     * 读一个 `res/values*` 目录下的 strings.xml，返回 `键 -> 内容`。
     *
     * 用 DOM 而不是正则扫文本：字符串里有 `<b>`、`&amp;`、`\'` 这类转义，
     * 正则切出来的内容会和运行时拿到的对不上。DOM 的 `textContent` 才等价于
     * `getString` 得到的原文。
     */
    private fun readStrings(dir: File): Map<String, String> {
        val file = File(dir, "strings.xml")
        assertTrue("找不到 ${file.absolutePath}", file.isFile)
        val doc =
            DocumentBuilderFactory
                .newInstance()
                .apply { isNamespaceAware = false }
                .newDocumentBuilder()
                .parse(file)
        val nodes = doc.getElementsByTagName("string")
        val out = LinkedHashMap<String, String>(nodes.length)
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val name = node.attributes?.getNamedItem("name")?.nodeValue ?: continue
            out[name] = node.textContent.orEmpty()
        }
        return out
    }

    /**
     * 取出一条文案里引用的位置参数编号（去重后升序）。
     *
     * 只认 `%n$` 这种**显式位置**参数。`%s` / `%d` 这种隐式参数不参与：
     * 它们按出现顺序绑定，跳号无从谈起，而本项目的文案一律用显式位置参数
     * （`%1$s`），隐式写法只出现在 `%%` 这种转义里。
     */
    private fun placeholderIndices(text: String): List<Int> =
        POSITIONAL
            .findAll(text)
            .map { it.groupValues[1].toInt() }
            .distinct()
            .sorted()
            .toList()

    private companion object {
        /** `%1$s` / `%2$d` 里的 `1` / `2`（`%` 后紧跟数字，再接 `$`） */
        val POSITIONAL = Regex("""%(\d+)\$""")
    }
}
