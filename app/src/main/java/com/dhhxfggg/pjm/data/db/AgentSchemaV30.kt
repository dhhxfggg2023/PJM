package com.dhhxfggg.pjm.data.db

import androidx.sqlite.db.SupportSQLiteDatabase

/** v29 → v30 显式迁移 SQL：软删除回收站、标签、操作账本、后台任务/自动化、会话置顶/分组、图集进度。 */
internal object AgentSchemaV30 {
    fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `files` ADD COLUMN `deletedAt` INTEGER")
        db.execSQL("ALTER TABLE `files` ADD COLUMN `originalCategory` TEXT")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_files_deletedAt_category_lastModified_id` ON `files`(`deletedAt`, `category`, `lastModified`, `id`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_files_deletedAt_importedDay` ON `files`(`deletedAt`, `importedDay`)")
        db.execSQL("ALTER TABLE `chat_sessions` ADD COLUMN `pinned` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `chat_sessions` ADD COLUMN `groupName` TEXT")
        db.execSQL("CREATE TABLE IF NOT EXISTS `tags` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `colorHex` TEXT, `createdAt` INTEGER NOT NULL)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_name` ON `tags`(`name`)")
        db.execSQL("CREATE TABLE IF NOT EXISTS `file_tags` (`fileId` INTEGER NOT NULL, `tagId` INTEGER NOT NULL, PRIMARY KEY(`fileId`, `tagId`))")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_file_tags_tagId` ON `file_tags`(`tagId`)")
        db.execSQL("CREATE TABLE IF NOT EXISTS `agent_action_batches` (`batchId` TEXT NOT NULL, `source` TEXT NOT NULL, `summary` TEXT NOT NULL, `status` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`batchId`))")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_action_batches_createdAt` ON `agent_action_batches`(`createdAt`)")
        db.execSQL("CREATE TABLE IF NOT EXISTS `agent_action_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `batchId` TEXT NOT NULL, `actionType` TEXT NOT NULL, `targetPath` TEXT NOT NULL, `beforeJson` TEXT, `afterJson` TEXT, `reversible` INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_action_items_batchId` ON `agent_action_items`(`batchId`)")
        db.execSQL("CREATE TABLE IF NOT EXISTS `agent_jobs` (`jobId` TEXT NOT NULL, `kind` TEXT NOT NULL, `title` TEXT NOT NULL, `targetId` TEXT, `payloadJson` TEXT NOT NULL, `status` TEXT NOT NULL, `progressDone` INTEGER NOT NULL DEFAULT 0, `progressTotal` INTEGER NOT NULL DEFAULT 0, `lastMessage` TEXT, `resultJson` TEXT, `actionBatchId` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`jobId`))")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_jobs_status_createdAt` ON `agent_jobs`(`status`, `createdAt`)")
        db.execSQL("CREATE TABLE IF NOT EXISTS `agent_automations` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `enabled` INTEGER NOT NULL, `triggerType` TEXT NOT NULL, `triggerConfigJson` TEXT NOT NULL, `pluginId` TEXT, `inputTemplateJson` TEXT, `lastRunAt` INTEGER, `lastStatus` TEXT, `consecutiveFailures` INTEGER NOT NULL DEFAULT 0, `wifiOnly` INTEGER NOT NULL DEFAULT 1, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_automations_enabled` ON `agent_automations`(`enabled`)")
        db.execSQL("CREATE TABLE IF NOT EXISTS `comic_progress` (`relativePath` TEXT NOT NULL, `pageIndex` INTEGER NOT NULL, `mode` TEXT NOT NULL, `direction` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`relativePath`))")
    }
}
