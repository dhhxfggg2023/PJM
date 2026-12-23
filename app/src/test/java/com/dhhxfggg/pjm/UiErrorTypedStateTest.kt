package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.audio.AudioEqExport
import com.dhhxfggg.pjm.domain.audio.AudioEqIoException
import com.dhhxfggg.pjm.domain.audio.AudioEqIoFailure
import com.dhhxfggg.pjm.domain.audio.AudioEqPackageIo
import com.dhhxfggg.pjm.ui.screen.EQ_IO_FAILURE_RESOURCES
import com.dhhxfggg.pjm.ui.screen.EqIoFailureTemplates
import com.dhhxfggg.pjm.ui.screen.PlaybackFailure
import com.dhhxfggg.pjm.ui.screen.audioEqIoFailureOf
import com.dhhxfggg.pjm.ui.screen.eqIoFailureTemplates
import com.dhhxfggg.pjm.ui.screen.exportFailureTitle
import com.dhhxfggg.pjm.ui.screen.importFailureTitle
import com.dhhxfggg.pjm.ui.screen.mediaLoadErrorRes
import com.dhhxfggg.pjm.ui.screen.playbackFailureMessageRes
import com.dhhxfggg.pjm.ui.screen.playbackFailureOf
import com.dhhxfggg.pjm.ui.viewmodel.MediaLoadError
import com.dhhxfggg.pjm.ui.viewmodel.SettingsError
import com.dhhxfggg.pjm.ui.viewmodel.SettingsErrorTemplates
import com.dhhxfggg.pjm.ui.viewmodel.settingsErrorNotice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 类型化 UI 错误状态的回归：
 * - PlaybackFailure 的 errorCode 分组（原先 describePlaybackError 直接返回中文 String）；
 * - MediaLoadError / SettingsError / AudioEqIoFailure 的类型到资源/文案映射（中文、英文两种语言）；
 * - 专属资源文件 strings_ui_errors.xml 的中英键与占位符成对；
 * - AudioEqPackageIo 的大文件、建目录、写文件、读取失败均以类型化原因收敛，成功路径不变。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UiErrorTypedStateTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val resDir = File("src/main/res")

    private fun localized(locale: Locale): Context {
        val config = Configuration(app.resources.configuration).apply { setLocale(locale) }
        return app.createConfigurationContext(config)
    }

    private fun assertNoChinese(text: String) {
        assertFalse("英文界面不应出现中文，实际：$text", text.any { it in '\u4e00'..'\u9fff' })
    }

    // ---------------- PlaybackFailure 分组：纯函数不依赖 ExoPlayer ----------------

    private fun failureOf(code: Int): PlaybackFailure = playbackFailureOf(code, "ERROR_CODE_NAME_$code")

    @Test
    fun codecGroupCoversDecoderAndUnsupportedContainer() {
        listOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        ).forEach { code ->
            assertEquals("errorCode=$code 应归为编码不支持", PlaybackFailure.CodecUnsupported, failureOf(code))
        }
    }

    @Test
    fun corruptGroupCoversMalformedContainerAndFileIo() {
        listOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        ).forEach { code ->
            assertEquals("errorCode=$code 应归为文件读取失败/损坏", PlaybackFailure.FileCorrupt, failureOf(code))
        }
    }

    @Test
    fun networkGroupCoversConnectionFailedAndTimeout() {
        listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        ).forEach { code ->
            assertEquals("errorCode=$code 应归为网络读取失败", PlaybackFailure.Network, failureOf(code))
        }
    }

    @Test
    fun audioOutputGroupCoversTrackInitAndWrite() {
        listOf(
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
        ).forEach { code ->
            assertEquals("errorCode=$code 应归为音频输出被占用", PlaybackFailure.AudioOutputOccupied, failureOf(code))
        }
    }

    @Test
    fun unknownCodeFallsBackToTechnicalCodeName() {
        // else 分支仍保留 errorCodeName，排障时能对照日志；不能退化成空串或中文兜底
        val unknown = playbackFailureOf(987654, "ERROR_CODE_REMOTE_ERROR")
        assertEquals(PlaybackFailure.Unknown("ERROR_CODE_REMOTE_ERROR"), unknown)
        assertNull("未知错误没有本地化资源，界面直接显示 codeName", playbackFailureMessageRes(unknown))
    }

    @Test
    fun knownGroupsMapToDistinctStringResources() {
        val ids =
            listOf(
                PlaybackFailure.CodecUnsupported,
                PlaybackFailure.FileCorrupt,
                PlaybackFailure.Network,
                PlaybackFailure.AudioOutputOccupied,
            ).map { failure ->
                val id = playbackFailureMessageRes(failure)
                assertNotNull("已知分组必须有资源映射: $failure", id)
                id!!
            }
        assertEquals("四个分组各自对应独立文案", 4, ids.toSet().size)
        assertEquals(R.string.playback_error_codec_unsupported, ids[0])
        assertEquals(R.string.playback_error_file_corrupt, ids[1])
        assertEquals(R.string.playback_error_network, ids[2])
        assertEquals(R.string.playback_error_audio_output_occupied, ids[3])
    }

    @Test
    fun playbackFailureResourcesResolveInBothLocales() {
        val zh = localized(Locale.SIMPLIFIED_CHINESE)
        val en = localized(Locale.ENGLISH)
        listOf(
            PlaybackFailure.CodecUnsupported,
            PlaybackFailure.FileCorrupt,
            PlaybackFailure.Network,
            PlaybackFailure.AudioOutputOccupied,
        ).forEach { failure ->
            val resId = playbackFailureMessageRes(failure)!!
            val zhText = zh.getString(resId)
            val enText = en.getString(resId)
            assertTrue("中文文案不能为空: $resId", zhText.isNotBlank())
            assertTrue("中文文案应含中文: $zhText", zhText.any { it in '\u4e00'..'\u9fff' })
            assertNoChinese(enText)
            assertTrue("中英文案不能相同: $failure", zhText != enText)
        }
    }

    // ---------------- MediaLoadError ----------------

    @Test
    fun missingMediaMapsToPathTemplateInBothLocales() {
        val error: MediaLoadError = MediaLoadError.Missing("images/gone.jpg")
        val resId = mediaLoadErrorRes(error)
        assertEquals(R.string.media_load_missing_path, resId)
        val zh = localized(Locale.SIMPLIFIED_CHINESE).getString(resId, "images/gone.jpg")
        val en = localized(Locale.ENGLISH).getString(resId, "images/gone.jpg")
        assertTrue("中文模板应带出缺失路径: $zh", zh.contains("images/gone.jpg"))
        assertTrue("英文模板应带出缺失路径: $en", en.contains("images/gone.jpg"))
        assertNoChinese(en)
    }

    // ---------------- SettingsError 纯格式化 ----------------

    private val templates =
        SettingsErrorTemplates(
            read = "读取设置失败",
            readDetail = "读取设置失败：%s",
            save = "保存设置失败",
            saveDetail = "保存设置失败：%s",
            reset = "重置设置失败",
            resetDetail = "重置设置失败：%s",
            unknownKey = "未知设置项：%s",
        )

    @Test
    fun noSettingsErrorFormatsToNull() {
        // 无错误时必须返回 null：设置页据此不弹提示；页面不得因此提前退出组合（另有源码守卫）
        assertNull(settingsErrorNotice(null, templates))
    }

    @Test
    fun settingsFailureUsesPlainTemplateWithoutDetail() {
        assertEquals("读取设置失败", settingsErrorNotice(SettingsError.Read(null), templates))
        assertEquals("读取设置失败", settingsErrorNotice(SettingsError.Read("   "), templates))
        assertEquals("保存设置失败", settingsErrorNotice(SettingsError.Save(null), templates))
        assertEquals("重置设置失败", settingsErrorNotice(SettingsError.Reset(null), templates))
    }

    @Test
    fun settingsFailureAppendsTechnicalDetailAsLiteral() {
        assertEquals("读取设置失败：disk full", settingsErrorNotice(SettingsError.Read("disk full"), templates))
        assertEquals("保存设置失败：disk full", settingsErrorNotice(SettingsError.Save("disk full"), templates))
        assertEquals("重置设置失败：disk full", settingsErrorNotice(SettingsError.Reset("disk full"), templates))
        // 细节里的格式符按字面显示，不会被再次解释或导致格式化异常
        assertEquals("保存设置失败：bad %s and %2\$d", settingsErrorNotice(SettingsError.Save("bad %s and %2\$d"), templates))
    }

    @Test
    fun unknownKeyCarriesTheKeyVerbatim() {
        assertEquals("未知设置项：no_such_setting_key", settingsErrorNotice(SettingsError.UnknownKey("no_such_setting_key"), templates))
        assertEquals("未知设置项：100%_key", settingsErrorNotice(SettingsError.UnknownKey("100%_key"), templates))
    }

    // ---------------- 专属资源文件：键与占位符成对 ----------------

    private val expectedKeys =
        setOf(
            "media_load_missing_path",
            "playback_error_codec_unsupported",
            "playback_error_file_corrupt",
            "playback_error_network",
            "playback_error_audio_output_occupied",
            "eq_io_export_dir_failed",
            "eq_io_export_write_failed",
            "eq_io_read_failed",
            "eq_io_unknown_reason",
            "eq_io_unknown_with_detail",
            "eq_export_no_share_target",
            "settings_error_read",
            "settings_error_read_detail",
            "settings_error_save",
            "settings_error_save_detail",
            "settings_error_reset",
            "settings_error_reset_detail",
            "settings_error_unknown_key",
        )

    private fun readStrings(dir: String): Map<String, String> {
        val file = File(resDir, "$dir/strings_ui_errors.xml")
        assertTrue("找不到 ${file.absolutePath}", file.isFile)
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
        val doc = factory.newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val name = node.attributes?.getNamedItem("name")?.nodeValue ?: continue
            out[name] = node.textContent.orEmpty()
        }
        return out
    }

    private fun placeholderIndices(text: String): List<Int> {
        val matches = Regex("""%(\d+)\$""").findAll(text)
        return matches
            .map { it.groupValues[1].toInt() }
            .distinct()
            .sorted()
            .toList()
    }

    @Test
    fun errorStringsExistInBothLocalesWithMatchingPlaceholders() {
        val zh = readStrings("values")
        val en = readStrings("values-en")
        // 只要求本切片负责的键齐全且中英成对；同一专属文件里后续追加的其它键不在此处判死
        assertTrue("strings_ui_errors.xml 缺少本切片负责的键: ${expectedKeys - zh.keys}", zh.keys.containsAll(expectedKeys))
        assertEquals("中英键必须成对", zh.keys, en.keys)
        val expectedPlaceholders =
            mapOf(
                "media_load_missing_path" to listOf(1),
                "eq_io_unknown_with_detail" to listOf(1),
                "settings_error_read_detail" to listOf(1),
                "settings_error_save_detail" to listOf(1),
                "settings_error_reset_detail" to listOf(1),
                "settings_error_unknown_key" to listOf(1),
            )
        zh.forEach { (key, value) ->
            assertTrue("$key 的中文文案不能为空", value.isNotBlank())
            assertEquals("$key 的占位符与预期不一致", expectedPlaceholders[key] ?: emptyList<Int>(), placeholderIndices(value))
            val english = en.getValue(key)
            assertTrue("$key 的英文文案不能为空", english.isNotBlank())
            assertEquals("$key 的中英占位符必须一致", placeholderIndices(value), placeholderIndices(english))
            assertNoChinese(english)
        }
    }

    // ---------------- AudioEqPackageIo：类型化失败 + 成功路径不变 ----------------

    @Test
    fun exportSuccessWritesDecodableFileUnderAudioExports(): Unit =
        runBlocking {
            val payload = AudioEqExport(enableEq = true, gainsDb = listOf(3.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, -2.0))
            val result = AudioEqPackageIo.writeExportFile(app, payload)
            val file = result.getOrNull()
            assertNotNull("正常导出必须成功: ${result.exceptionOrNull()}", file)
            assertEquals("导出文件仍在 audio_exports 目录", File(app.cacheDir, "audio_exports").absolutePath, file!!.parentFile?.absolutePath)
            assertTrue("导出文件名应保持 pjm-audio-eq-*.json 约定: ${file.name}", Regex("pjm-audio-eq-\\d{8}-\\d{6}\\d{3}\\.json").matches(file.name))
            val decoded = AudioEqExport.decode(file.readText(Charsets.UTF_8))
            assertNotNull("导出的 JSON 必须可被重新解析", decoded)
            assertEquals(payload.gainsDb, decoded!!.gainsDb)
            assertTrue("不应残留 .tmp 中间文件", file.parentFile!!.listFiles()!!.none { it.name.endsWith(".tmp") })
        }

    @Test
    fun writeReportsCreateDirWhenDirectoryCannotBeCreated() {
        // 用「已存在的普通文件」占住目录路径：dir.exists() 为 true 但无法写入文件，prepareDir 返回 false 模拟 mkdirs 失败
        val blocker = File(app.cacheDir, "blocked-audio-exports")
        blocker.writeText("not a dir")
        val failure = runCatching { AudioEqPackageIo.writeExportText(blocker, "{}", prepareDir = { false }) }.exceptionOrNull()
        val typed = failure as? AudioEqIoException
        assertNotNull("应抛类型化异常，实际: $failure", typed)
        assertEquals(AudioEqIoFailure.CreateDir, typed!!.failure)
        // 诊断摘要为英文技术信息，不含中文内置文案
        assertNoChinese(typed.message.orEmpty())
    }

    @Test
    fun writeReportsWriteFileWhenRenameCannotLand() {
        val dir = File(app.cacheDir, "audio-write-fail-test")
        dir.deleteRecursively()
        dir.mkdirs()
        // 目标文件名处放一个非空目录：临时文件能写成功，但 renameTo 到非空目录在 Windows/Linux 都必然失败
        val target = File(dir, "pjm-audio-eq-fixed.json").apply { mkdirs() }
        File(target, "occupant").writeText("x")
        val failure = runCatching { AudioEqPackageIo.writeExportText(dir, "{\"x\":1}", nameSuffix = "fixed") }.exceptionOrNull()
        val typed = failure as? AudioEqIoException
        assertNotNull("应抛类型化异常，实际: $failure", typed)
        assertEquals(AudioEqIoFailure.WriteFile, typed!!.failure)
        assertTrue("失败时必须清掉临时文件", dir.listFiles()!!.none { it.name.endsWith(".tmp") })
        assertTrue("目标目录不应被破坏", target.isDirectory && File(target, "occupant").isFile)
    }

    @Test
    fun readBoundedReturnsExactTextAtLimitAndRejectsOneByteOver() {
        val limit = AudioEqExport.MAX_TEXT_BYTES
        assertFalse(AudioEqPackageIo.exceedsLimit(limit.toLong()))
        assertTrue(AudioEqPackageIo.exceedsLimit(limit.toLong() + 1))
        val exact = ByteArray(limit) { 'a'.code.toByte() }
        assertEquals("恰好等于上限应允许读入", limit, AudioEqPackageIo.readBounded(ByteArrayInputStream(exact)).length)
        val over = ByteArray(limit + 1) { 'a'.code.toByte() }
        val failure = runCatching { AudioEqPackageIo.readBounded(ByteArrayInputStream(over)) }.exceptionOrNull()
        assertEquals("超限 1 字节也必须报 TOO_LARGE", AudioEqIoFailure.TooLarge, (failure as AudioEqIoException?)?.failure)
    }

    @Test
    fun readBoundedMapsIoFailureAndUnknownFailure() {
        val ioError =
            object : InputStream() {
                override fun read(): Int = throw IOException("pipe broke")
            }
        val ioFailure = runCatching { AudioEqPackageIo.readBounded(ioError) }.exceptionOrNull() as? AudioEqIoException
        assertEquals("读取中的 IOException 归为 READ_FAILED", AudioEqIoFailure.ReadFailed, ioFailure?.failure)
        val weird =
            object : InputStream() {
                override fun read(): Int = throw IllegalStateException("provider crashed")
            }
        val unknownFailure = runCatching { AudioEqPackageIo.readBounded(weird) }.exceptionOrNull() as? AudioEqIoException
        assertEquals("意外异常归为 UNKNOWN，并保留技术详情", AudioEqIoFailure.Unknown("provider crashed"), unknownFailure?.failure)
        assertEquals(-1L, AudioEqPackageIo.declaredBytes { throw SecurityException("no afd") })
        assertEquals(42L, AudioEqPackageIo.declaredBytes { 42L })
    }

    @Test
    fun readTextSuccessAndTooLargeThroughContentResolver(): Unit =
        runBlocking {
            val okUri = Uri.parse("content://pjm.test/audio_eq_ok.json")
            val text = "{\"format\":\"pjm-audio-eq\",\"version\":1,\"gainsDb\":[0,0,0,0,0,0,0,0,0,0]}"
            shadowOf(app.contentResolver).registerInputStream(okUri, ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))
            assertEquals(text, AudioEqPackageIo.readText(app, okUri).getOrNull())

            val bigUri = Uri.parse("content://pjm.test/audio_eq_big.json")
            val big = ByteArray(AudioEqExport.MAX_TEXT_BYTES + 1) { ' '.code.toByte() }
            shadowOf(app.contentResolver).registerInputStreamSupplier(bigUri) { ByteArrayInputStream(big) as InputStream }
            val bigResult = AudioEqPackageIo.readText(app, bigUri)
            val failure = bigResult.exceptionOrNull() as? AudioEqIoException
            assertEquals("真实读取路径超限也必须报 TOO_LARGE", AudioEqIoFailure.TooLarge, failure?.failure)

            // 文档能打开但读取中途抛 IOException：真实 readText 路径必须归为 READ_FAILED（而非把英文异常当用户文案）
            val brokenUri = Uri.parse("content://pjm.test/audio_eq_broken.json")
            shadowOf(app.contentResolver).registerInputStream(
                brokenUri,
                object : InputStream() {
                    override fun read(): Int = throw IOException("backing document vanished")
                },
            )
            val broken = AudioEqPackageIo.readText(app, brokenUri).exceptionOrNull() as? AudioEqIoException
            assertEquals("读取中途 IO 失败归为 READ_FAILED", AudioEqIoFailure.ReadFailed, broken?.failure)
            assertNotNull("类型化失败应保留底层 IOException 作为 cause", broken?.cause)
        }

    private fun sampleTemplates(context: Context): EqIoFailureTemplates = eqIoFailureTemplates(context)

    @Test
    fun audioEqFailureTitlesMapByTypeInBothLocales() {
        listOf(Locale.SIMPLIFIED_CHINESE to true, Locale.ENGLISH to false).forEach { (locale, chinese) ->
            val context = localized(locale)
            val templates = sampleTemplates(context)
            val tooLarge = importFailureTitle(AudioEqIoFailure.TooLarge, templates)
            assertEquals("TOO_LARGE 仍走 eq_import_too_large", context.getString(R.string.eq_import_too_large), tooLarge)
            val readFailed = importFailureTitle(AudioEqIoFailure.ReadFailed, templates)
            assertTrue("READ_FAILED 应带入 eq_io_read_failed: $readFailed", readFailed.contains(templates.readFailed))
            assertTrue("READ_FAILED 应套 eq_import_failed 模板: $readFailed", readFailed.startsWith(context.getString(R.string.eq_import_failed, "").trimEnd()))
            val unknown = importFailureTitle(AudioEqIoFailure.Unknown("bad stream"), templates)
            assertTrue("UNKNOWN 应附带技术细节: $unknown", unknown.contains("bad stream"))
            assertTrue("UNKNOWN 应使用本地化未知原因: $unknown", unknown.contains(templates.unknownReason))
            val blankUnknown = importFailureTitle(AudioEqIoFailure.Unknown("  "), templates)
            assertFalse("无细节时不应出现空括号: $blankUnknown", blankUnknown.contains("()"))
            val dir = exportFailureTitle(AudioEqIoFailure.CreateDir, templates)
            assertTrue("CreateDir 应带入 eq_io_export_dir_failed: $dir", dir.contains(templates.createDir))
            val write = exportFailureTitle(AudioEqIoFailure.WriteFile, templates)
            assertTrue("WriteFile 应带入 eq_io_export_write_failed: $write", write.contains(templates.writeFile))
            val expUnknown = exportFailureTitle(AudioEqIoFailure.Unknown("rename exploded"), templates)
            assertTrue("导出 UNKNOWN 应附带技术细节: $expUnknown", expUnknown.contains("rename exploded"))
            if (chinese) {
                assertTrue("中文导出失败模板应含「导出」: $dir", dir.contains("导出"))
            } else {
                listOf(tooLarge, readFailed, unknown, dir, write, expUnknown).forEach { assertNoChinese(it) }
                assertTrue("英文 TOO_LARGE 应是 eq_import_too_large 英文原文: $tooLarge", tooLarge.contains("too large"))
            }
        }
    }

    @Test
    fun rawThrowableAndForeignExceptionCollapseToTypedFailures() {
        assertEquals(AudioEqIoFailure.ReadFailed, audioEqIoFailureOf(AudioEqIoException(AudioEqIoFailure.ReadFailed)))
        assertEquals(AudioEqIoFailure.Unknown("disk full"), audioEqIoFailureOf(IOException("disk full")))
        assertEquals(AudioEqIoFailure.Unknown("IOException"), audioEqIoFailureOf(IOException()))
    }

    @Test
    fun everyAudioEqFailureHasLocalizedResource() {
        // 资源绑定是单一事实来源：每个 AudioEqIoFailure 都有对应模板 id，且同语言下互不相同、可解析
        val res = EQ_IO_FAILURE_RESOURCES
        val ids = listOf(res.exportFailed, res.importFailed, res.tooLarge, res.createDir, res.writeFile, res.readFailed, res.unknownReason, res.unknownWithDetail, res.noShareTarget)
        assertEquals("9 条 EQ 失败模板资源 id 不应重复", ids.size, ids.toSet().size)
        val zh = localized(Locale.SIMPLIFIED_CHINESE)
        val en = localized(Locale.ENGLISH)
        ids.forEach { id ->
            val zhRaw = zh.getString(id)
            val enRaw = en.getString(id)
            assertTrue("中文模板不能为空: $id", zhRaw.isNotBlank())
            assertTrue("英文模板不能为空: $id", enRaw.isNotBlank())
            assertNoChinese(enRaw)
        }
        val failures: List<AudioEqIoFailure> =
            listOf(
                AudioEqIoFailure.TooLarge,
                AudioEqIoFailure.CreateDir,
                AudioEqIoFailure.WriteFile,
                AudioEqIoFailure.ReadFailed,
                AudioEqIoFailure.Unknown(null),
            )
        failures.forEach { failure ->
            assertTrue("技术摘要不能为空: $failure", failure.technicalSummary().isNotBlank())
            assertNoChinese(failure.technicalSummary())
        }
    }

    // ---------------- 源码守卫：旧中文兜底不得回归 / 设置页不得提前 return ----------------

    @Test
    fun viewModelAndDomainSourcesNoLongerCarryChineseUserFacingFallbacks() {
        val vm = File("src/main/java/com/dhhxfggg/pjm/ui/viewmodel/SettingsViewModel.kt").readText(Charsets.UTF_8)
        listOf("\"设置读取失败\"", "\"设置保存失败\"", "\"设置重置失败\"", "\"未知设置项：\$key\"").forEach { literal ->
            assertFalse("SettingsViewModel 不应再持有中文用户文案 $literal", vm.contains(literal))
        }
        val mediaVm = File("src/main/java/com/dhhxfggg/pjm/ui/viewmodel/MediaDetailViewModel.kt").readText(Charsets.UTF_8)
        assertFalse("MediaDetailViewModel 不应再拼中文加载失败文案", mediaVm.contains("\"文件不存在或已从索引中移除"))
        val io = File("src/main/java/com/dhhxfggg/pjm/domain/audio/AudioEqPackageIo.kt").readText(Charsets.UTF_8)
        listOf("无法创建导出目录", "无法写入导出文件", "无法读取所选文件", "TOO_LARGE").forEach { removed ->
            assertFalse("AudioEqPackageIo 不应再以中文异常/魔法串表达失败: $removed", io.contains("\"$removed\""))
        }
    }

    @Test
    fun settingsScreenDoesNotEarlyReturnWhenThereIsNoError() {
        // 回归：settingsErrorText 曾写成 `?: return`，正常无错误时整个设置页直接空白。
        val screen = File("src/main/java/com/dhhxfggg/pjm/ui/screen/SettingsScreen.kt").readText(Charsets.UTF_8)
        assertTrue("无错误时必须给出空串而不是提前 return", screen.contains("settingsErrorNotice(settingsError, settingsErrorTemplates()) ?: \"\""))
        assertFalse("不得对 settingsErrorNotice 使用 ?: return", Regex("settingsErrorNotice\\([^\\n]*\\?:\\s*return").containsMatchIn(screen))
        assertTrue("LaunchedEffect 必须以 settingsError == null 作为不弹提示的闸门", screen.contains("if (settingsError == null) return@LaunchedEffect"))
    }
}
