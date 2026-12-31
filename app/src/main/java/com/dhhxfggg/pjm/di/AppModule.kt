package com.dhhxfggg.pjm.di

import android.content.Context
import androidx.room.Room
import com.dhhxfggg.pjm.data.db.AgentDao
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.db.ComicProgressDao
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.ManagedAppDao
import com.dhhxfggg.pjm.data.db.TakeoverJobDao
import com.dhhxfggg.pjm.data.db.TransferQueryDao
import com.dhhxfggg.pjm.data.db.ViewHistoryDao
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.data.repository.FileRepositoryImpl
import com.dhhxfggg.pjm.domain.agent.host.HostKvFactory
import com.dhhxfggg.pjm.domain.agent.host.HostPlatform
import com.dhhxfggg.pjm.domain.ai.AiEngine
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AndroidCabinetFileLocator
import com.dhhxfggg.pjm.domain.ai.CabinetFileLocator
import com.dhhxfggg.pjm.domain.ai.ChatSessionControls
import com.dhhxfggg.pjm.domain.ai.RegistryAiEngine
import com.dhhxfggg.pjm.domain.ai.RemoteAiProvider
import com.dhhxfggg.pjm.domain.net.SegmentedDownloader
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
     * 「库内相对路径 → 磁盘文件」的定位器。
     *
     * 接口是为了让领域层（聊天附件要读正文、渲染 PDF 页）不必持有 Context；
     * 实现是唯一知道「路径怎么拼」的地方（CabinetManager）。
     * 必须显式 @Binds：构造注入只让**实现**可注入，接口本身仍然没有绑定。
     */
    @Binds
    @Singleton
    abstract fun bindCabinetFileLocator(locator: AndroidCabinetFileLocator): CabinetFileLocator

    /** 宿主能力总线（`pjm.*`）的生产平台适配器：资源柜/归档/阅读/知识库/媒体的薄适配层。 */
    @Binds
    @Singleton
    abstract fun bindHostPlatform(platform: AndroidHostPlatform): HostPlatform

    /** `pjm.kv.*` 的落盘实现：按插件分库的 SharedPreferences，额度由 HostKvStore 约束。 */
    @Binds
    @Singleton
    abstract fun bindHostKvFactory(factory: AndroidHostKvFactory): HostKvFactory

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

        @Provides
        @Singleton
        fun provideTransferQueryDao(database: AppDatabase): TransferQueryDao = database.transferQueryDao()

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

        @Provides
        @Singleton
        fun provideChatSessionControls(chatDao: ChatDao): ChatSessionControls = ChatSessionControls(chatDao)

        @Provides
        @Singleton
        fun provideAgentDao(database: AppDatabase): AgentDao = database.agentDao()

        @Provides
        @Singleton
        fun provideComicProgressDao(database: AppDatabase): ComicProgressDao = database.comicProgressDao()

        /**
         * 提供分段下载器。
         *
         * 做成单例而不是各处 new：每个实例都有自己的连接池与线程池，
         * 两个实例并存时同一主机的连接会各占一份，服务端看到的并发数翻倍。
         */
        @Provides
        @Singleton
        fun provideSegmentedDownloader(): SegmentedDownloader = SegmentedDownloader()

        /** 提供远端 AI 提供方。 */
        @Provides
        @Singleton
        fun provideRemoteAiProvider(
            @ApplicationContext context: Context,
            providerStore: AiProviderStore,
        ): RemoteAiProvider = RemoteAiProvider(context, providerStore)
    }
}
