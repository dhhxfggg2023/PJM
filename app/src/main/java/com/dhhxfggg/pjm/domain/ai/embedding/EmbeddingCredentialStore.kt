package com.dhhxfggg.pjm.domain.ai.embedding

import android.content.Context
import com.dhhxfggg.pjm.domain.ai.AiCredentialStore

/**
 * 向量服务的 Key 槽位。
 *
 * 凭据仍由 [AiCredentialStore] 实际加密保存，这里只固定一个**不再和对话档案共用**
 * 的 owner id。用独立槽位而不是复用聊天档案：向量服务常常是另一家（OpenAI、
 * 硅基流动、本机 Ollama），Key 也常常不同；复用会在换聊天 Key 时静默打断向量请求。
 */
object EmbeddingCredentialStore {
    /** 不是 AiProviderProfile 的 id；只是凭据槽位名，不会出现在服务档案列表里 */
    private const val OWNER_ID = "embedding"

    fun save(
        context: Context,
        apiKey: String,
    ): Boolean = AiCredentialStore.saveForProfile(context, OWNER_ID, apiKey)

    fun load(context: Context): String = AiCredentialStore.loadForProfile(context, OWNER_ID)

    fun hasKey(context: Context): Boolean = AiCredentialStore.hasKeyForProfile(context, OWNER_ID)

    fun clear(context: Context) {
        AiCredentialStore.clearForProfile(context, OWNER_ID)
    }
}
