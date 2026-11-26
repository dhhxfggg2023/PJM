package com.dhhxfggg.pjm.domain.util

/**
 * 统一的成功/失败结果类型：用可判定的分支替代可空返回与裸异常。
 *
 * domain 层的挂起函数以它作为返回值，调用方据 [isSuccess] 或
 * [onSuccess]/[onFailure] 决定后续流程。
 */
sealed class PjmResult<out T> {
    data class Success<out T>(
        val data: T,
    ) : PjmResult<T>()

    data class Failure(
        val message: String,
        val errorCode: Int = -1,
        val exception: Throwable? = null,
    ) : PjmResult<Nothing>()

    /** 是否为成功分支 */
    val isSuccess: Boolean get() = this is Success

    /** 是否为失败分支 */
    val isFailure: Boolean get() = this is Failure

    /** 成功时返回数据，失败时返回 null */
    fun getOrNull(): T? = (this as? Success)?.data

    /** 失败且带有异常时返回该异常 */
    fun exceptionOrNull(): Throwable? = (this as? Failure)?.exception
}

/** 成功时执行 [action]，返回原结果以便链式调用 */
inline fun <T> PjmResult<T>.onSuccess(action: (T) -> Unit): PjmResult<T> {
    if (this is PjmResult.Success) action(data)
    return this
}

/** 失败时执行 [action]，返回原结果以便链式调用 */
inline fun <T> PjmResult<T>.onFailure(action: (PjmResult.Failure) -> Unit): PjmResult<T> {
    if (this is PjmResult.Failure) action(this)
    return this
}
