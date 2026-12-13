package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.isChatModelId
import com.dhhxfggg.pjm.domain.ai.isEmbeddingModelId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 向量模型与对话模型的分类。
 *
 * ### 防的是什么
 * 语义检索的模型选择器只列出「像向量模型」的条目。分类一旦失灵：
 *  - 全是聊天模型 → 用户建索引时一直 400；
 *  - 全是空 → 用户以为没有可用模型，功能变成死路。
 *
 * 分类只能按模型名猜（OpenAI 兼容的 /models 不声明能力），所以这里钉住
 * 常见命名，同时确认聊天模型不会被误判成向量模型。
 */
class AiModelKindTest {
    @Test
    fun commonEmbeddingModelsAreRecognized() {
        listOf(
            "text-embedding-3-small",
            "text-embedding-ada-002",
            "bge-m3",
            "bge-large-zh-v1.5",
            "nomic-embed-text",
            "mxbai-embed-large",
            "gte-Qwen2-7B-instruct",
            "e5-mistral-7b-instruct",
            "jina-embeddings-v3",
            "voyage-3-large",
            "embed-english-v3.0",
        ).forEach { id ->
            assertTrue("$id 应该被认成向量模型", isEmbeddingModelId(id))
            assertFalse("$id 不应被自动选为聊天模型", isChatModelId(id))
        }
    }

    @Test
    fun chatModelsAreNotMistakenForEmbeddings() {
        listOf(
            "deepseek-chat",
            "deepseek-flash",
            "gpt-4o",
            "gpt-4o-mini",
            "glm-5.4",
            "kimi-k2-turbo-preview",
            "qwen3",
            "claude-sonnet-4",
        ).forEach { id ->
            assertTrue("$id 应该仍可用于聊天", isChatModelId(id))
            assertFalse("$id 不是向量模型", isEmbeddingModelId(id))
        }
    }

    @Test
    fun nonEmbeddingNonChatModelsStayOutOfBothPools() {
        // 语音、审核、绘图模型既不应该出现在向量选择器里，也不该被自动选去聊天。
        listOf("whisper-1", "tts-1", "omni-moderation-latest", "dall-e-3").forEach { id ->
            assertFalse("$id 不是向量模型", isEmbeddingModelId(id))
            assertFalse("$id 不应被自动选为聊天模型", isChatModelId(id))
        }
    }
}
