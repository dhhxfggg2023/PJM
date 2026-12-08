package com.dhhxfggg.pjm.domain.util

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 把一次 OkHttp 请求接成可取消的挂起函数，供全项目的网络调用复用。
 *
 * ### 为什么不用 `execute()`
 * `execute()` 是阻塞调用，它不读协程的取消状态：协程被取消后，调用线程仍然卡在
 * 建立连接或读响应上，要等 readTimeout 才返回。取消发生在界面层时，这段等待
 * 对用户就是「点了没反应」。这里改用 `enqueue` + [suspendCancellableCoroutine]，
 * 并在取消时 `cancel()` 这次调用，取消会真正落到连接上。
 *
 * ### 返回值由调用方关闭
 * 这里只把 [Response] 交出去，不替调用方读或关响应体 —— 读多少、按什么编码读
 * 由调用方决定。所以**调用方必须**用 `use { }` 包住，例如
 * `client.callAwait(request).use { response -> ... }`，否则响应体与连接不会被释放。
 *
 * 已经拿到响应、但协程在恢复前就被取消时，这里会直接关掉该响应：
 * 此刻没有调用方能接手它，不关就是连接泄漏。
 */
suspend fun OkHttpClient.callAwait(request: Request): Response =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        // execute() 的阻塞不可中断；enqueue 之后才有一个能被 cancel() 打断的句柄。
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    // 取消后 resume 会抛异常，先看协程是否还活着。
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    if (continuation.isActive) {
                        continuation.resume(response)
                    } else {
                        response.close()
                    }
                }
            },
        )
    }
