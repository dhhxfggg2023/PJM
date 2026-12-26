package com.dhhxfggg.pjm.domain.plugin

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * GitHub 私有 Release 客户端。
 *
 * 官方契约：下载私有 Release 资产需 `Accept: application/octet-stream` +
 * `Authorization: Bearer <PAT>`，API 返回 200 或 302 到签名 URL。
 * 令牌只发给 `api.github.com`；跨 host 重定向时由 [authGuard] 主动剥离，
 * 防止 PAT 随 302 泄漏到 CDN。
 */
class PrivatePluginSourceClient(
    private val http: OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .addNetworkInterceptor(authGuard)
            .build(),
) {
    sealed interface Result<out T> {
        data class Ok<T>(
            val data: T,
        ) : Result<T>

        data class Failed(
            val message: String,
        ) : Result<Nothing>
    }

    /** 列出该私有源最近Release里的 `.pjmplugin` 资产。 */
    fun listAssets(
        source: PrivatePluginSource,
        token: String,
    ): Result<List<PrivatePluginAsset>> {
        val url = PrivatePluginSourceRules.apiBase(source.owner, source.repo) + "/releases?per_page=10"
        val request = baseRequest(url, token).header("Accept", "application/vnd.github+json").build()
        return execute(request) { body -> PrivatePluginReleaseParser.parseReleases(source.id, body) }
    }

    /** 下载一个资产到临时文件；超过 [MAX_ASSET_BYTES] 立即中止。 */
    fun downloadAsset(
        source: PrivatePluginSource,
        token: String,
        asset: PrivatePluginAsset,
        target: File,
    ): Result<File> {
        if (asset.sourceId != source.id) return Result.Failed("资产不属于该插件源")
        val url = PrivatePluginSourceRules.apiBase(source.owner, source.repo) + "/releases/assets/" + asset.assetId
        val request = baseRequest(url, token).header("Accept", "application/octet-stream").build()
        return try {
            http.newCall(request).execute().use { response ->
                val err = httpError(response)
                if (err != null) return Result.Failed(err)
                val body = response.body ?: return Result.Failed("响应为空")
                val declared = body.contentLength()
                if (declared > MAX_ASSET_BYTES) return Result.Failed("插件包超过 32 MB 上限")
                var written = 0L
                FileOutputStream(target).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            written += n
                            if (written > MAX_ASSET_BYTES) return Result.Failed("插件包超过 32 MB 上限")
                            out.write(buf, 0, n)
                        }
                    }
                }
                if (written == 0L) return Result.Failed("插件包为空")
                Result.Ok(target)
            }
        } catch (e: Exception) {
            Result.Failed(e.message ?: "下载失败")
        }
    }

    private fun baseRequest(
        url: String,
        token: String,
    ): Request.Builder =
        Request
            .Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "PJM-PrivatePlugins")

    private fun <T> execute(
        request: Request,
        parse: (String) -> T,
    ): Result<T> =
        try {
            http.newCall(request).execute().use { response ->
                val err = httpError(response)
                if (err != null) return Result.Failed(err)
                val body = response.body?.string().orEmpty()
                Result.Ok(parse(body))
            }
        } catch (e: Exception) {
            Result.Failed(e.message ?: "网络请求失败")
        }

    private fun httpError(response: Response): String? =
        when (response.code) {
            in 200..299 -> null
            401 -> "令牌无效或已过期，请更新私有源令牌"
            403 -> "令牌无权访问该私有仓库（需 Contents: Read-only）或 API 限流"
            404 -> "仓库或插件资产不存在，或令牌无访问权限"
            else -> "GitHub 返回 ${response.code}"
        }

    private companion object {
        const val MAX_ASSET_BYTES = 32L * 1024 * 1024

        /** 跨 host 重定向（如 302 到 signed CDN）时剥掉 Authorization。 */
        val authGuard =
            Interceptor { chain ->
                val original = chain.request()
                val host = original.url.host
                val request =
                    if (host != "api.github.com" && original.header("Authorization") != null) {
                        original.newBuilder().removeHeader("Authorization").build()
                    } else {
                        original
                    }
                chain.proceed(request)
            }
    }
}
