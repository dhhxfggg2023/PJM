package com.dhhxfggg.pjm.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 一个聊天会话。
 *
 * @property id 会话标识（UUID 字符串），跨会话引用的唯一键
 * @property title 会话标题，取首条用户消息的前若干字
 * @property createdAt 创建时间
 * @property updatedAt 最后一条消息的时间，列表按它倒序
 * @property archived 已归档：归档的会话不出现在默认列表里，但消息仍在
 * @property pinned 是否置顶（主对话永远置顶）
 * @property groupName 分组名；null = 未分组
 * @property personaId 这个会话指定的人格 id；null = 用全局默认人格。
 *   存 id 而不是存整份人格：「当前用哪份人格」只有一个所有者（人格库），
 *   把人格内容抄进每个会话，用户改了人格后已有会话就永远停在改动前的内容上。
 */
@Entity(tableName = "chat_sessions")
data class ChatSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val archived: Boolean = false,
    val personaId: String? = null,
    val pinned: Boolean = false,
    val groupName: String? = null,
)
