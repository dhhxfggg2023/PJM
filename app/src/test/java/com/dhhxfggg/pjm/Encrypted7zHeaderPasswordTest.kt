package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchiveSpacePrecheck
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 7z **头部加密**（7-Zip 的「加密文件名」模式）的密码流程。
 *
 * ### 这个缺陷是怎么来的
 *
 * 头部加密的 7z，整个头部都被加密：没有密码时**连条目表都读不出来**
 * （commons-compress 抛 `PasswordRequiredException`）。
 *
 * 解压前的空间预检要读条目表来算「要预留多少空间」，于是撞上了这个异常。
 * 当时的处理是「读不到就退回保守估算」，而保守估算用的是
 * `压缩包体积 × MAX_EXPANSION_RATIO` —— 那个常量是给「拦截谎报体积」设的**上限**，
 * 十万倍，拿它当「预计展开体积」用，等于要求 4 MB 的包预留 400 GB 空间。
 *
 * 手机上永远是「空间不足」，预检抛空间异常，而这个异常发生在**密码框之前**：
 * 用户根本没机会输密码，包被当成普通文件入库 ——
 * 与最初要修的 bug 一模一样的症状。
 *
 * ### 本测试钉住的不变量
 *
 * 1. **没有密码时必须弹密码框**，不能报「磁盘空间不足」；
 * 2. **给了正确密码时必须解开**，且预检不能因此误杀；
 * 3. **密码错误时必须再问一次**，不能把包当普通文件入库。
 *
 * 夹具由 7-Zip 生成（密码见 `app/src/test/resources/sevenz-fixtures.md`）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Encrypted7zHeaderPasswordTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun fixture(name: String): File {
        val bytes = javaClass.classLoader!!.getResourceAsStream(name).use { it!!.readBytes() }
        val target = File(context.cacheDir, "hdr_" + name)
        target.writeBytes(bytes)
        return target
    }

    private fun headerEncrypted(): File = fixture("sevenz-encrypted-header.7z")

    private fun contentEncrypted(): File = fixture("sevenz-encrypted-content.7z")

    /**
     * 没有密码时必须走「需要密码」这条路。
     *
     * 旧实现在这里抛的是空间异常（IOException），
     * 调用方收到后把原包按普通文件入库 —— 用户永远看不到密码框。
     */
    @Test
    fun headerEncryptedArchiveAsksForPasswordInsteadOfReportingNoSpace() {
        val archive = headerEncrypted()

        try {
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(archive)) { _, input -> input.readBytes() }
            }
            fail("头部加密的 7z 必须请求密码，而不是报『磁盘空间不足』")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("密码框里必须是这个包的名字", archive.name, e.fileName)
        }
    }

    /** 给了正确密码就必须解开：预检不能因为「头部加密」而误杀好包。 */
    @Test
    fun headerEncryptedArchiveExtractsWithTheRightPassword() {
        val archive = headerEncrypted()
        val extracted = mutableMapOf<String, String>()

        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(archive),
                    password = "PjmHeaderSecret".toCharArray(),
                ) { name, input -> extracted[name] = input.readBytes().toString(Charsets.UTF_8) }
            }

        assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
        assertTrue("必须解出条目，实际=$extracted", extracted.isNotEmpty())
        assertEquals("encrypted-header-7z-payload", extracted.values.first().trim())
    }

    /** 密码错误时必须再问一次密码，不能把包当成普通文件入库。 */
    @Test
    fun headerEncryptedArchiveWithWrongPasswordAsksAgain() {
        val archive = headerEncrypted()
        try {
            runBlocking {
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(archive),
                    password = "wrong-password".toCharArray(),
                ) { _, input -> input.readBytes() }
            }
            fail("错误密码必须重新请求密码，而不是按普通文件入库")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals(archive.name, e.fileName)
        }
    }

    /**
     * 只加密内容的 7z：条目表可读，没有密码时也应该问密码。
     *
     * 这条守住「预检读到了条目表也不能误判」——
     * 之前这条路径不受影响，但预检改动后必须仍然成立。
     */
    @Test
    fun contentEncryptedArchiveAsksForPassword() {
        val archive = contentEncrypted()
        try {
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(archive)) { _, input -> input.readBytes() }
            }
            fail("只加密内容的 7z 也必须请求密码")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals(archive.name, e.fileName)
        }
    }

    @Test
    fun contentEncryptedArchiveExtractsWithTheRightPassword() {
        val archive = contentEncrypted()
        val extracted = mutableMapOf<String, String>()

        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(archive),
                    password = "PjmContentSecret".toCharArray(),
                ) { name, input -> extracted[name] = input.readBytes().toString(Charsets.UTF_8) }
            }

        assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
        assertTrue("必须解出条目，实际=$extracted", extracted.isNotEmpty())
    }

    /**
     * 预检读不到条目表时必须报「需要密码」，**绝不能**报空间不足。
     *
     * ### 为什么直调预检而不是走公共路径
     *
     * 走公共路径（extractArchive）测不到这个缺陷：旧实现在**空间够**的时候
     * 会一路走到真正的解压阶段，那时才因为「头部加密读不出条目」而弹密码框 ——
     * 看起来是对的。可一旦空间不够（手机上装满了、或包大到要求几百 GB），
     * 预检就先抛空间异常，用户永远看不到密码框。
     *
     * 也就是说：**旧实现的失败与否取决于设备的剩余空间**。
     * 同一个缺陷在不同手机上表现不一致，正是因为它挂在空间上。
     * 这种「看运气」的缺陷只能靠直调预检来钉 ——
     * 直调时无论机器有多少空闲空间，旧实现都拿不出「需要密码」这个结论。
     *
     * 三参数调用在修复前后签名一致（密码是带默认值的第四个参数），
     * 所以本测试在旧代码上能正常编译运行，红是真的红，不是编译失败。
     */
    @Test
    fun precheckReportsNeedsPasswordInsteadOfDemandingSpace() {
        val archive = headerEncrypted()

        try {
            ArchiveSpacePrecheck.precheckSevenZ(
                context = context,
                probeUri = Uri.fromFile(archive),
                archiveSize = archive.length(),
            )
            fail("预检读不到条目表时必须报「需要密码」，不能默默放行也不能报空间不足")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            // 正是要的结果
        }
    }

    /**
     * 源码级守卫：预检**不得**再出现「读不到条目表就按压缩包体积 × 上限撑空间」的写法。
     *
     * 这条守的是**口径**本身。行为测试盖不住它 ——
     * 旧口径在包不大时会侥幸通过，测试全绿而真机上照样炸。
     */
    @Test
    fun precheckNeverFallsBackToExpansionRatioSpaceReservation() {
        val source =
            java.io
                .File("src/main/java/com/dhhxfggg/pjm/domain/util/ArchiveSpacePrecheck.kt")
                .readText(Charsets.UTF_8)

        assertFalse(
            "预检不得用「压缩包体积 × 膨胀比上限」撑空间：那会让读不到条目表的包要求几百 GB",
            source.contains("precheckExpansionRatio"),
        )
        // 注意：**不能**禁掉膨胀比判定本身（requiredSpaceFor 里那行是对的 ——
        // 它拦的是「条目头谎报体积」，不是撑空间）。
        // 要禁的是「把这个上限当成预计展开体积去 ensureDiskSpace」这种用法，
        // 判据是：撑空间的那一行必须以 archiveSize 为**乘数**。
        val spaceReservation =
            source
                .lines()
                .filter { it.contains("MAX_EXPANSION_RATIO") && it.contains("ensureDiskSpace") }
        assertTrue(
            "膨胀比上限不得与 ensureDiskSpace 出现在同一行：" + spaceReservation,
            spaceReservation.isEmpty(),
        )
    }
}
