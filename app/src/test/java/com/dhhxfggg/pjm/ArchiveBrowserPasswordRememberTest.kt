package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 浏览压缩包时输入的密码必须被**记住**（而不只是本次会话内有效）。
 *
 * ### 缺陷背景
 *
 * 压缩包浏览页（ArchiveBrowserScreen）里有两条要密码的路径：
 *
 * 1. **整包加密头**（连文件名都是密的）：目录列不出来 → 弹密码框；
 * 2. **数据加密**（文件名明文、只有内容加密）：点开某个条目 → 弹密码框。
 *
 * 旧实现里，这两条路径拿到的密码都只写进 Composable 的局部状态变量，
 * **从不调用 remember**：
 *
 * - 路径 1 的 onSubmitPassword = { password = passwordInput } —— 只有赋值；
 * - 路径 2 的 onPasswordHit = { ArchivePasswordStore.touch(context, hit) } ——
 *   touch 的语义是「把**已在密码本里**的密码挪到队首」，
 *   用户刚手输的密码根本不在密码本里，touch 什么也没做。
 *
 * 结果：用户在 PJM 里输入密码查看压缩包内容，密码**不会被保存、不会被复用**。
 * 下次浏览同一个包还要再输一遍，下次导入这个包也不会自动尝试它。
 *
 * 只有**入库**路径（IngestionEngine.extractWithRememberedPassword）才记得住，
 * 于是「记住解压密码」这个功能在浏览路径上等于没有。
 *
 * ### 为什么用源码级断言
 *
 * 真正验证「密码被记住」需要真机 AndroidKeyStore（JVM 里没有，见
 * ArchivePasswordStoreTest），且要驱动整条 UI 交互。
 * 这里守的是**调用点**：helper 存在但没人调，等于没修 ——
 * 这正是仓库里 AiSentPayloadTest 用的同一手法。
 */
class ArchiveBrowserPasswordRememberTest {
    private val screenSource: String =
        java.io.File("src/main/java/com/dhhxfggg/pjm/ui/screen/viewer/ArchiveBrowserScreen.kt").readText(Charsets.UTF_8)

    private val memorySource: String =
        java.io.File("src/main/java/com/dhhxfggg/pjm/ui/screen/viewer/ArchivePasswordMemory.kt").readText(Charsets.UTF_8)

    private val previewSource: String =
        java.io.File("src/main/java/com/dhhxfggg/pjm/ui/screen/viewer/ArchiveEntryPreview.kt").readText(Charsets.UTF_8)

    @Test
    fun entryPasswordHitRemembersThePassword() {
        assertTrue(
            "条目级密码命中后必须走 remember（新增到密码本），不能只 touch" +
                "—— 用户刚手输的密码不在密码本里，只 touch 等于没保存",
            previewSource.contains("ArchivePasswordMemory.rememberHit(context, hit)"),
        )
    }

    @Test
    fun wholeArchivePasswordIsRemembered() {
        assertTrue(
            "整包加密头的密码也必须 remember：否则用户每次打开同一个包都要重输",
            screenSource.contains("ArchivePasswordMemory.rememberTyped(context, passwordInput)"),
        )
    }

    @Test
    fun passwordMemoryUsesRememberNotTouch() {
        // 助手内部必须用 remember（新增 + 去重 + 挪到队首），不能用 touch。
        // touch 只提升已在密码本里的密码，且不检查「功能是否开启」——
        // 用它会在用户关闭「记住密码」之后仍然写盘。
        assertTrue(
            "密码记忆必须走 ArchivePasswordStore.remember",
            memorySource.contains("ArchivePasswordStore.remember(context, password)"),
        )
        assertTrue(
            "不得用 touch 代替 remember：touch 不会新增，且不检查功能开关",
            !memorySource.contains("ArchivePasswordStore.touch("),
        )
    }
}
