package com.dhhxfggg.pjm.di

import android.content.Context
import androidx.room.Room
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.ManagedAppDao
import com.dhhxfggg.pjm.data.db.TakeoverJobDao
import com.dhhxfggg.pjm.data.db.ViewHistoryDao
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.data.repository.FileRepositoryImpl
import com.dhhxfggg.pjm.domain.ai.AiEngine
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.RegistryAiEngine
import com.dhhxfggg.pjm.domain.ai.RemoteAiProvider
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.CabinetDeleteTool
import com.dhhxfggg.pjm.domain.ai.tool.CabinetReadFileTool
import com.dhhxfggg.pjm.domain.ai.tool.CabinetReadTool
import com.dhhxfggg.pjm.domain.ai.tool.CabinetRenameTool
import com.dhhxfggg.pjm.domain.ai.tool.LogReadTool
import com.dhhxfggg.pjm.domain.ai.tool.RandomImageTool
import com.dhhxfggg.pjm.domain.ai.tool.ReadWebPageTool
import com.dhhxfggg.pjm.domain.ai.tool.SettingsReadTool
import com.dhhxfggg.pjm.domain.ai.tool.SettingsWriteTool
import com.dhhxfggg.pjm.domain.ai.tool.ViewCabinetImageTool
import com.dhhxfggg.pjm.domain.ai.tool.WebSearchTool
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt 依赖注入模块：提供数据库、各 DAO，并把 [FileRepositoryImpl] 绑定到接口。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AppModule {
    /** 把 [FileRepositoryImpl] 绑定到 [FileRepository] 接口。 */
    @Binds
    @Singleton
    abstract fun bindFileRepository(fileRepositoryImpl: FileRepositoryImpl): FileRepository

    /**
     * 把 [RegistryAiEngine] 绑定到 [AiEngine] 接口。
     *
     * 界面与领域层只依赖 [AiEngine]，具体提供方由 [AiProviderRegistry] 决定。
     */
    @Binds
    @Singleton
    abstract fun bindAiEngine(registryAiEngine: RegistryAiEngine): AiEngine

    companion object {
        /**
         * 提供 Room 数据库实例，WAL 日志模式以支持读写并发。
         *
         * 不注册 fallbackToDestructiveMigration：schema 变更必须提供显式
         * Migration（见 [AppDatabase.MIGRATIONS]），版本不一致时按 fail-fast 崩溃，
         * 绝不静默删库重建。
         */
        @Provides
        @Singleton
        fun provideAppDatabase(
            @ApplicationContext context: Context,
        ): AppDatabase =
            Room
                .databaseBuilder(
                    context,
                    AppDatabase::class.java,
                    "pjm_app_database",
                ).setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(*AppDatabase.MIGRATIONS)
                .build()

        /** 提供 [FileDao]。 */
        @Provides
        @Singleton
        fun provideFileDao(database: AppDatabase): FileDao = database.fileDao()

        /** 提供浏览历史 DAO（发现页的「没看过优先」）。 */
        @Provides
        @Singleton
        fun provideViewHistoryDao(database: AppDatabase): ViewHistoryDao = database.viewHistoryDao()

        /** 提供「应用接管」的 DAO：被接管应用列表。 */
        @Provides
        @Singleton
        fun provideManagedAppDao(database: AppDatabase): ManagedAppDao = database.managedAppDao()

        /** 提供「应用接管」的 DAO：接管任务记录与失败计数。 */
        @Provides
        @Singleton
        fun provideTakeoverJobDao(database: AppDatabase): TakeoverJobDao = database.takeoverJobDao()

        /** 提供聊天记录 DAO。 */
        @Provides
        @Singleton
        fun provideChatDao(database: AppDatabase): ChatDao = database.chatDao()

        /** 提供远端 AI 提供方。 */
        @Provides
        @Singleton
        fun provideRemoteAiProvider(
            @ApplicationContext context: Context,
            providerStore: AiProviderStore,
        ): RemoteAiProvider = RemoteAiProvider(context, providerStore)

        /**
         * 组装 AI 工具目录。
         *
         * ### 为什么工具列表在这里组装而不是在注册表里
         * 工具列表是**一份事实**，它有两个读者：注册表本身，和组装它的这里。
         * 两处各写一份，迟早不一致（加了工具忘了改另一处）。
         *
         * ### 这份目录就是「AI 能做的一切」
         * 设计约束是**目录完整**：凡是人能做的，AI 都要有对应工具；
         * 「人要能设置约束范围」则由 [com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy]
         * 在**同一份目录**上挂不同的审批档位实现 —— 不是两份能力清单。
         *
         * 加工具时只改这一处，闸门会按动作类别自动决定放行 / 要批准 / 拒绝。
         */
        @Provides
        @Singleton
        fun provideAiToolRegistry(
            // 资源柜：读元数据 / 读内容 / 改名 / 删除 / 随机取图
            cabinetTool: CabinetReadTool,
            cabinetReadFileTool: CabinetReadFileTool,
            cabinetRenameTool: CabinetRenameTool,
            cabinetDeleteTool: CabinetDeleteTool,
            randomImageTool: RandomImageTool,
            // 诊断日志
            logTool: LogReadTool,
            // 设置：读 / 写（含壁纸、主题、缩放）
            settingsReadTool: SettingsReadTool,
            settingsWriteTool: SettingsWriteTool,
            // 联网：搜索 / 读网页（未配置时这两个工具不会出现在清单里）
            webSearchTool: WebSearchTool,
            readWebPageTool: ReadWebPageTool,
            viewCabinetImageTool: ViewCabinetImageTool,
        ): AiToolRegistry =
            AiToolRegistry(
                listOf(
                    cabinetTool,
                    cabinetReadFileTool,
                    cabinetRenameTool,
                    cabinetDeleteTool,
                    randomImageTool,
                    viewCabinetImageTool,
                    logTool,
                    settingsReadTool,
                    settingsWriteTool,
                    webSearchTool,
                    readWebPageTool,
                ),
            )
    }
}
