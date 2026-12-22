package com.dhhxfggg.pjm.di

import com.dhhxfggg.pjm.domain.audio.AudioEqAction
import com.dhhxfggg.pjm.domain.capability.AppAction
import com.dhhxfggg.pjm.domain.transfer.TransferServerAction
import com.dhhxfggg.pjm.domain.transfer.TransferServerControl
import com.dhhxfggg.pjm.domain.transfer.TransferServerRuntime
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/** 应用动作的登记处：新增一个能力只加一行绑定。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AppActionModule {
    @Binds
    @Singleton
    abstract fun bindTransferServerControl(runtime: TransferServerRuntime): TransferServerControl

    @Binds
    @IntoSet
    @Singleton
    abstract fun bindTransferServerAction(action: TransferServerAction): AppAction

    @Binds
    @IntoSet
    @Singleton
    abstract fun bindAudioEqAction(action: AudioEqAction): AppAction
}
