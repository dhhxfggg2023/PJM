package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 通过 GitHub Release 检查更新，并在应用内下载安装。
 *
 * 匿名访问公开仓库的 API，与本地安装版本比较。
 *
 * 本文件是「应用内安装」这条供应链通道的唯一入口，三条约束缺一不可：
 * 1. 下载地址白名单：只接受 https 与 GitHub 自家域名。Release JSON 是不可信网络数据，
 *    任何能改写响应的一方（企业或私人 CA、恶意代理、仓库被接管）都可能把 URL 指向任意主机。
 * 2. 安装包签名比对：下载完成后解析 APK 签名证书，必须与已安装包的证书一致，否则丢弃。
 *    白名单只能防换主机，防不住在 GitHub 上换包。
 * 3. 体积上限：防止恶意或异常响应写满缓存目录。
 */
object UpdateChecker {
    private const val TAG = "UpdateChecker"
    private const val GITHUB_API = "https://api.github.com/repos/dhhxfggg2023/PJM/releases/latest"
    private const val RELEASE_PAGE = "https://github.com/dhhxfggg2023/PJM/releases/latest"
    private const val TIMEOUT_MS = 15000

    /** 下载目录，位于 cache 下 */
    private const val DOWNLOAD_DIR = "pjm_updates"

    /** 允许下载 APK 的域名；GitHub Release 会重定向到 objects.githubusercontent.com */
    private val ALLOWED_DOWNLOAD_HOSTS =
        setOf(
            "github.com",
            "api.github.com",
            "codeload.github.com",
            "objects.githubusercontent.com",
            "github-releases.githubusercontent.com",
            "release-assets.githubusercontent.com",
        )

    /** 安装包体积上限，防止恶意响应写满缓存 */
    private const val MAX_APK_BYTES = 300L * 1024 * 1024

    /** 检查结果 */
    sealed class CheckResult {
        /**
         * 发现新版本。
         *
         * [apkSizeBytes] 是安装包字节数，来自 Release asset 的 `size`；
         * null = Release 里没声明。界面据此**不显示**大小，
         * 绝不写死「约 4~5 MB」：安装包每版都变，硬编码的体量提示很快就是错的，
         * 而它正好影响用户「现在下不下」的判断。
         */
        data class UpdateAvailable(
            val latestVersion: String, // 远程 tag，如 v1.8.8
            val currentVersion: String, // 本地版本，如 1.8.7
            val releaseNotes: String, // 发布说明
            val releaseUrl: String, // 发布页
            val apkUrl: String, // APK 直链，来自 Release asset
            val apkSizeBytes: Long? = null, // 安装包字节数；null = 没声明
        ) : CheckResult()

        /** 已是最新 */
        data class UpToDate(
            val currentVersion: String,
        ) : CheckResult()

        /** 检查失败（无网络/仓库不存在等） */
        data class Failed(
            val message: String,
        ) : CheckResult()
    }

    /** 下载结果 */
    sealed class DownloadResult {
        data class Success(
            val apkFile: File,
        ) : DownloadResult()

        data class Error(
            val message: String,
        ) : DownloadResult()
    }

    /** 本地安装的版本名；读取失败时返回「未知」 */
    fun getLocalVersionName(context: Context): String =
        try {
            val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pkgInfo.versionName ?: "未知"
        } catch (_: PackageManager.NameNotFoundException) {
            "未知"
        }

    /** 检查是否有新版本；内部切换到 IO 调度器执行网络请求 */
    suspend fun checkForUpdate(context: Context): CheckResult =
        withContext(Dispatchers.IO) {
            val current = getLocalVersionName(context)
            try {
                val conn = URL(GITHUB_API).openConnection() as HttpURLConnection
                try {
                    conn.requestMethod = "GET"
                    conn.connectTimeout = TIMEOUT_MS
                    conn.readTimeout = TIMEOUT_MS
                    conn.setRequestProperty("Accept", "application/vnd.github+json")
                    conn.setRequestProperty("User-Agent", "PJM-Android")

                    if (conn.responseCode != 200) {
                        return@withContext CheckResult.Failed("无法连接更新服务器 (HTTP ${conn.responseCode})")
                    }
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(body)
                    // 版本前缀同时接受小写 v 与大写 V：tag 由人工填写，两种写法都出现过
                    val latestTag = json.optString("tag_name", "").removePrefix("v").removePrefix("V")
                    val releaseNotes = json.optString("body", "").take(500)
                    val htmlUrl = json.optString("html_url", RELEASE_PAGE)

                    if (latestTag.isEmpty()) {
                        return@withContext CheckResult.Failed("远程版本信息为空")
                    }
                    // 版本号解析失败必须报失败态：把不可解析的版本按 0 处理时，
                    // 本地版本无法解析（如 versionName 为空）会让远程永远被判定为更新，界面持续提示有更新。
                    // 因此先校验两侧都能解析。
                    if (parseVersion(latestTag) == null) {
                        return@withContext CheckResult.Failed("远程版本号格式无法解析: $latestTag")
                    }
                    if (parseVersion(current) == null) {
                        return@withContext CheckResult.Failed("无法解析本地版本号: $current")
                    }
                    // 版本比较按段进行数字比较，支持 1.8.7 与 1.10.0 这类形式
                    return@withContext if (isNewer(latestTag, current)) {
                        // 从 assets 中找第一个 .apk 的直链与体积。
                        // 体积取 Release asset 自己声明的 `size`：安装包大小每版都变，
                        // 界面上写死「约 4~5 MB」必然过期，而它又正好是用户决定要不要
                        // 现在下载的依据之一。
                        val apk = findApkAsset(json)
                        if (apk == null) {
                            CheckResult.Failed("远程未找到 APK 安装包")
                        } else {
                            CheckResult.UpdateAvailable(
                                latestVersion = latestTag,
                                currentVersion = current,
                                releaseNotes = releaseNotes,
                                releaseUrl = htmlUrl,
                                apkUrl = apk.first,
                                apkSizeBytes = apk.second,
                            )
                        }
                    } else {
                        CheckResult.UpToDate(current)
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                PjmLogger.w(TAG, "检查更新失败: ${e.message}")
                CheckResult.Failed("网络异常，请稍后重试")
            }
        }

    /**
     * 从 Release JSON 的 assets 中取 APK 的下载直链与体积。
     *
     * 只接受通过 [isTrustedDownloadUrl] 校验的地址。
     * 体积取 asset 的 `size` 字段；缺这个字段时返回 null（界面据此不显示大小，
     * 而不是编一个数字）。
     *
     * @return 直链 to 字节数（可能为 null）
     */
    private fun findApkAsset(json: JSONObject): Pair<String, Long?>? {
        return try {
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "").lowercase()
                if (name.endsWith(".apk")) {
                    val url = asset.optString("browser_download_url", "")
                    if (url.isEmpty()) continue
                    if (!isTrustedDownloadUrl(url)) {
                        // 直接拒绝并记录，不跳过继续找下一个：出现不可信地址本身即异常信号
                        PjmLogger.e(TAG, "拒绝不可信的 APK 下载地址: $url")
                        return null
                    }
                    val size = asset.optLong("size", 0L).takeIf { it > 0L }
                    return url to size
                }
            }
            null
        } catch (e: Exception) {
            PjmLogger.w(TAG, "解析 APK 直链失败: ${e.message}")
            null
        }
    }

    /**
     * 下载地址白名单校验：协议必须是 https，且 host 在 [ALLOWED_DOWNLOAD_HOSTS] 内。
     *
     * 声明为 internal 供单元测试直接验证。
     */
    internal fun isTrustedDownloadUrl(raw: String): Boolean =
        try {
            val url = URL(raw)
            url.protocol.equals("https", ignoreCase = true) &&
                url.host.lowercase() in ALLOWED_DOWNLOAD_HOSTS
        } catch (_: Exception) {
            false
        }

    /**
     * 校验下载到的 APK 与已安装包同源：包名一致且签名证书一致。
     *
     * 判定为「归档包的证书集合被已安装包的证书集合包含」；已安装侧取
     * signingCertificateHistory，以兼容密钥轮换。
     */
    private fun isSameSignerAsInstalled(
        context: Context,
        apkFile: File,
    ): Boolean {
        val pm = context.packageManager
        val flags =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
        return try {
            val archive = pm.getPackageArchiveInfo(apkFile.absolutePath, flags) ?: return false
            if (archive.packageName != context.packageName) {
                PjmLogger.e(TAG, "APK 包名不匹配: ${archive.packageName}")
                return false
            }
            val archiveDigests = apkSignerDigests(archive, historyPreferred = false)
            val installedDigests = apkSignerDigests(pm.getPackageInfo(context.packageName, flags), historyPreferred = true)
            if (archiveDigests.isEmpty() || installedDigests.isEmpty()) {
                PjmLogger.e(TAG, "无法读取签名证书，拒绝安装")
                return false
            }
            // 除了「与已安装包一致」，还要求命中内置的证书指纹白名单：
            // 只比对已安装包时，信任根就是设备上当前那一份 —— 同签名的伪造安装包
            // （克隆应用/被替换的安装）会让校验自动成立。判定逻辑见 UpdateSignaturePolicy。
            val trusted = UpdateSignaturePolicy.isTrusted(archiveDigests, installedDigests)
            if (!trusted) {
                PjmLogger.e(TAG, "APK 签名不在可信集合内，已丢弃")
            }
            trusted
        } catch (e: Exception) {
            PjmLogger.e(TAG, "签名校验失败", e)
            false
        }
    }

    /** 取签名证书的 SHA-256 摘要集合 */
    private fun apkSignerDigests(
        info: PackageInfo,
        historyPreferred: Boolean,
    ): Set<String> {
        val signatures: Array<Signature>? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signing = info.signingInfo
                when {
                    signing == null -> null
                    signing.hasMultipleSigners() -> signing.apkContentsSigners
                    historyPreferred -> signing.signingCertificateHistory
                    else -> signing.apkContentsSigners
                }
            } else {
                @Suppress("DEPRECATION")
                info.signatures
            }
        return signatures
            ?.map { sig ->
                MessageDigest
                    .getInstance("SHA-256")
                    .digest(sig.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            }?.toSet()
            ?: emptySet()
    }

    /**
     * 在应用内下载 APK：流式写入 cache 目录并回调进度。
     *
     * @param onProgress 取值 0f 到 1f
     */
    suspend fun downloadApk(
        context: Context,
        url: String,
        onProgress: (Float) -> Unit = {},
    ): DownloadResult =
        withContext(Dispatchers.IO) {
            // 再次校验地址：即使调用方绕过 checkForUpdate，也不能跳过白名单
            if (!isTrustedDownloadUrl(url)) {
                PjmLogger.e(TAG, "下载地址不在白名单内: $url")
                return@withContext DownloadResult.Error("下载地址不可信，已阻止")
            }

            // 清理旧下载残留
            val dir = File(context.cacheDir, DOWNLOAD_DIR)
            dir.deleteRecursively()
            dir.mkdirs()
            val apkFile = File(dir, "pjm_update.apk")

            var conn: HttpURLConnection? = null
            try {
                // 关闭自动重定向，手工逐跳校验 Location。
                // 开启自动重定向时，跳转目标不会被校验：Location 指向任意主机都会被直接跟随下载。
                var currentUrl = url
                var finalConn: HttpURLConnection? = null
                for (hop in 0 until 5) {
                    if (!isTrustedDownloadUrl(currentUrl)) {
                        PjmLogger.e(TAG, "下载地址不在白名单内: $currentUrl")
                        return@withContext DownloadResult.Error("下载地址不可信，已阻止")
                    }
                    val c = URL(currentUrl).openConnection() as HttpURLConnection
                    conn = c
                    c.requestMethod = "GET"
                    c.connectTimeout = TIMEOUT_MS
                    c.readTimeout = 30000
                    c.setRequestProperty("User-Agent", "PJM-Android")
                    c.instanceFollowRedirects = false
                    val code = c.responseCode
                    if (code in 301..308 && code != 304) {
                        val location = c.getHeaderField("Location")
                        if (location.isNullOrBlank()) {
                            return@withContext DownloadResult.Error("重定向缺少 Location")
                        }
                        // 相对 Location 按当前 URL 解析，下一跳仍需通过白名单校验
                        currentUrl = runCatching { URL(URL(currentUrl), location).toString() }.getOrDefault(location)
                        c.disconnect()
                        conn = null
                        continue
                    }
                    if (code != 200) {
                        return@withContext DownloadResult.Error("下载失败 (HTTP $code)")
                    }
                    finalConn = c
                    break
                }
                val code = finalConn?.responseCode ?: return@withContext DownloadResult.Error("重定向次数过多，已阻止")
                if (code != 200) {
                    return@withContext DownloadResult.Error("下载失败 (HTTP $code)")
                }
                conn = finalConn
                val total = conn.contentLengthLong
                if (total > MAX_APK_BYTES) {
                    return@withContext DownloadResult.Error("安装包体积异常，已阻止")
                }
                var downloaded = 0L
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)

                conn.inputStream.use { input ->
                    apkFile.outputStream().use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            downloaded += read
                            // 服务器可能不返回 Content-Length，需边下边校验上限
                            if (downloaded > MAX_APK_BYTES) {
                                apkFile.delete()
                                return@withContext DownloadResult.Error("安装包体积异常，已阻止")
                            }
                            output.write(buffer, 0, read)
                            if (total > 0) {
                                onProgress((downloaded.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
                if (apkFile.length() <= 0) {
                    return@withContext DownloadResult.Error("下载内容为空")
                }
                // 有 Content-Length 时必须校验实际收到的字节数：截断的包会让
                // getPackageArchiveInfo 解析失败，用户看到的是「签名校验未通过」而非「下载不完整」。
                if (total > 0 && downloaded != total) {
                    apkFile.delete()
                    return@withContext DownloadResult.Error("下载不完整（$downloaded/$total 字节），请重试")
                }
                // 签名不一致的包直接丢弃，不得交给系统安装器
                if (!isSameSignerAsInstalled(context, apkFile)) {
                    apkFile.delete()
                    return@withContext DownloadResult.Error("安装包签名校验未通过，已丢弃")
                }
                DownloadResult.Success(apkFile)
            } catch (e: Exception) {
                PjmLogger.e(TAG, "APK 下载失败", e)
                apkFile.delete()
                DownloadResult.Error("下载失败：${e.message ?: "网络异常"}")
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Exception) {
                }
            }
        }

    /**
     * 通过 FileProvider 拉起系统安装器。
     *
     * Android 8.0 起必须先获得「安装未知应用」授权，否则安装器会被拒绝拉起，
     * 用户只看到无法安装却不知道去哪里开启。未授权时先引导到系统授权页并返回 false，
     * 由调用方用 `R.string.msg_update_install_fallback` 提示允许后重试。
     *
     * @return true 表示已拉起安装界面；未授权时为 false
     */
    fun installApk(
        context: Context,
        apkFile: File,
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            PjmLogger.w(TAG, "缺少「安装未知应用」授权，引导到系统设置")
            openUnknownSourcesSettings(context)
            return false
        }
        return launchInstaller(context, apkFile)
    }

    /**
     * 打开本应用的「安装未知应用」授权页；失败只记日志，调用方仍拿到 false。
     *
     * [Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES] 是 API 26 才有的常量，而 minSdk = 24。
     * 虽然当前唯一调用方已经做了版本判断，但函数自身不设防：任何人以后直接调用，
     * 在 24/25 上都会走到一个不存在的 action（最轻是 ActivityNotFoundException，
     * 某些 ROM 上表现为设备卡在空白页）。这里补上自守卫。
     */
    private fun openUnknownSourcesSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            val intent =
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:" + context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(intent)
        } catch (e: Exception) {
            PjmLogger.w(TAG, "打开「安装未知应用」设置失败: " + e.message)
        }
    }

    private fun launchInstaller(
        context: Context,
        apkFile: File,
    ): Boolean =
        try {
            val uri: Uri =
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile,
                )
            val intent =
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            PjmLogger.e(TAG, "拉起安装失败", e)
            false
        }

    /** 用系统浏览器打开 Release 页面，作为应用内安装的兜底 */
    fun openReleasePage(context: Context) {
        try {
            val intent =
                Intent(Intent.ACTION_VIEW, Uri.parse(RELEASE_PAGE)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(intent)
        } catch (e: Exception) {
            PjmLogger.e(TAG, "无法打开 Release 页面", e)
        }
    }

    /**
     * 解析版本号的数字段；一个数字段都没有时返回 null，表示不可比较。
     *
     * 与 [isNewer] 互补：[isNewer] 只做宽松比较，本函数用于前置校验两侧能否比较，
     * 避免把解析不出的版本号当成 0 去比而永远判定有新版本。
     */
    internal fun parseVersion(raw: String): List<Int>? =
        raw
            .removePrefix("v")
            .removePrefix("V")
            .split(".")
            .mapNotNull { it.toIntOrNull() }
            .takeIf { it.isNotEmpty() }

    /**
     * 逐段比较版本号，判断 [a] 是否比 [b] 新；非数字段被忽略（`1.8.7-beta` 按 1.8.7 处理）。
     *
     * 声明为 internal 供纯 JVM 单元测试直接调用。
     */
    internal fun isNewer(
        a: String,
        b: String,
    ): Boolean {
        val pa = a.split(".").mapNotNull { it.toIntOrNull() }
        val pb = b.split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val na = pa.getOrElse(i) { 0 }
            val nb = pb.getOrElse(i) { 0 }
            if (na != nb) return na > nb
        }
        return false
    }
}
