package com.dhhxfggg.pjm.di

import com.dhhxfggg.pjm.domain.ai.tool.AppControlPack
import com.dhhxfggg.pjm.domain.ai.tool.CabinetPack
import com.dhhxfggg.pjm.domain.ai.tool.CapabilityPack
import com.dhhxfggg.pjm.domain.ai.tool.DiagnosticsPack
import com.dhhxfggg.pjm.domain.ai.tool.PluginAuthoringPack
import com.dhhxfggg.pjm.domain.ai.tool.PluginRunPack
import com.dhhxfggg.pjm.domain.ai.tool.SettingsPack
import com.dhhxfggg.pjm.domain.ai.tool.WebPack
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/**
 * 能力包的登记处：**加一个包只改这一个文件的一行**。
 *
 * ### 为什么用集合注入而不是再写一个大 listOf
 * 每个包自己声明 `@Inject` 构造，Hilt 把它们装进一个 `Set`，
 * 装配方拿到的就是「全部包」，不需要知道有几个、分别是谁。
 * 之前的写法是一个 11 参数函数 + 手写 listOf：加一个工具要改三处
 * （类、参数、列表），漏一处不会编译失败，只是那个能力悄悄不生效。
 *
 * 现在往**已有**的包里加能力，连这个文件都不用碰。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class CapabilityModule {
    @Binds
    @IntoSet
    @Singleton
    abstract fun bindAppControlPack(pack: AppControlPack): CapabilityPack

    @Binds
    @IntoSet
    @Singleton
    abstract fun bindCabinetPack(pack: CabinetPack): CapabilityPack

    @Binds
    @IntoSet
    @Singleton
    abstract fun bindDiagnosticsPack(pack: DiagnosticsPack): CapabilityPack

    @Binds
    @IntoSet
    @Singleton
    abstract fun bindPluginAuthoringPack(pack: PluginAuthoringPack): CapabilityPack

    @Binds
    @IntoSet
    @Singleton
    abstract fun bindPluginRunPack(pack: PluginRunPack): CapabilityPack

    @Binds
    @IntoSet
    @Singleton
    abstract fun bindSettingsPack(pack: SettingsPack): CapabilityPack

    @Binds
    @IntoSet
    @Singleton
    abstract fun bindWebPack(pack: WebPack): CapabilityPack
}
