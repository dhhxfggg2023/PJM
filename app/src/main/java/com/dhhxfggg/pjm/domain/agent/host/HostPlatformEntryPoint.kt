package com.dhhxfggg.pjm.domain.agent.host

import android.content.Context
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/** 应用作用域里宿主能力平台适配器的入口；供没有 Hilt 构造注入的工具/注册处取用。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface HostPlatformEntryPoint {
    fun hostPlatform(): HostPlatform
}

/**
 * 取生产平台适配器。
 *
 * 没有 Hilt 图的纯 JVM/无应用进程环境（例如直接构造工具的单测）返回 null，
 * 调用方退回 [UnavailableHostPlatform]：纯工具照常可用，平台相关调用明确报错。
 */
fun hostPlatformOrNull(context: Context): HostPlatform? =
    runCatching {
        EntryPointAccessors.fromApplication(context.applicationContext, HostPlatformEntryPoint::class.java).hostPlatform()
    }.getOrNull()
