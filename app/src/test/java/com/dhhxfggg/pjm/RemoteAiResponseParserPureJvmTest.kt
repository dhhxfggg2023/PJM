package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.domain.ai.RemoteAiResponseParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RemoteAiResponseParser 的流式分块、非流式正文与工具提议解析契约（纯 JVM）。 */
class RemoteAiResponseParserPureJvmTest {
    @Test
    fun nonStreamingContentAndToolCallsAreParsed() {
        val body =
            """
            {"choices":[{"message":{"content":"你好","tool_calls":[
              {"id":"call_1","function":{"name":"read_file","arguments":"{\"path\":\"a.txt\"}"}},
              {"id":"call_2","function":{"name":"list_files","arguments":"{}"}}
            ]}}]}
            """.trimIndent()
        assertEquals("你好", RemoteAiResponseParser.parseNonStreaming(body))
        val calls = RemoteAiResponseParser.parseToolCalls(body)
        assertEquals(2, calls.size)
        assertEquals("call_1", calls[0].id)
        assertEquals("read_file", calls[0].name)
        assertEquals("{\"path\":\"a.txt\"}", calls[0].arguments)
        assertEquals("call_2", calls[1].id)
        assertEquals("list_files", calls[1].name)
    }

    @Test
    fun nonStreamingToleratesEmptyChoicesMissingFieldsAndBadJson() {
        assertEquals("", RemoteAiResponseParser.parseNonStreaming(""))
        assertEquals("", RemoteAiResponseParser.parseNonStreaming("not-json"))
        assertEquals("", RemoteAiResponseParser.parseNonStreaming("""{"choices":[]}"""))
        assertEquals("", RemoteAiResponseParser.parseNonStreaming("""{"choices":[{"message":{}}]}"""))
        assertEquals("", RemoteAiResponseParser.parseNonStreaming("""{"choices":[{"message":{"content":null}}]}"""))
        assertEquals("x", RemoteAiResponseParser.parseNonStreaming("""{"choices":[{"message":{"content":"x"}},{"message":{"content":"y"}}]}"""))
    }

    @Test
    fun toolCallProposalSkipsEntriesWithoutFunctionObject() {
        val body =
            """
            {"choices":[{"message":{"tool_calls":[
              {"id":"a"},
              {"id":"b","function":{"name":"t","arguments":"1"}}
            ]}}]}
            """.trimIndent()
        val calls = RemoteAiResponseParser.parseToolCalls(body)
        assertEquals(1, calls.size)
        assertEquals("b", calls.single().id)
        assertTrue(RemoteAiResponseParser.parseToolCalls("not-json").isEmpty())
        assertTrue(RemoteAiResponseParser.parseToolCalls("""{"choices":[{"message":{}}]}""").isEmpty())
        assertTrue(RemoteAiResponseParser.parseToolCalls("""{"choices":[]}""").isEmpty())
    }

    @Test
    fun streamingChunkWithContentReasoningFinishReasonAndUsage() {
        val data =
            """
            {"choices":[{"delta":{"content":"你","reasoning_content":"思考中"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":10,"completion_tokens":4,"prompt_cache_hit_tokens":3}}
            """.trimIndent()
        val chunk = RemoteAiResponseParser.parseChunk(data)
        assertEquals("你", chunk.content)
        assertEquals("思考中", chunk.reasoning)
        assertEquals("stop", chunk.finishReason)
        assertEquals(10, chunk.usage.promptTokens)
        assertEquals(3, chunk.usage.cachedTokens)
        assertFalse(chunk.malformed)
        assertNull(chunk.error)
    }

    @Test
    fun streamingChunkFallsBackToReasoningFieldAndTreatsNullFinishReasonAsAbsent() {
        val data = """{"choices":[{"delta":{"reasoning":"thinking"},"finish_reason":null}]}"""
        val chunk = RemoteAiResponseParser.parseChunk(data)
        assertEquals("thinking", chunk.reasoning)
        assertNull(chunk.finishReason)
        assertEquals("", chunk.content)
    }

    @Test
    fun streamingChunkDropsLiteralNullContentAndReadsToolCallDeltas() {
        val nullDelta = """{"choices":[{"delta":{"content":"null"}}]}"""
        val chunk = RemoteAiResponseParser.parseChunk(nullDelta)
        assertEquals("", chunk.content)

        val toolDelta =
            """
            {"choices":[{"delta":{"tool_calls":[
              {"index":0,"id":"call_9","function":{"name":"search","arguments":"{\"q\":"}},
              {"function":{"arguments":"null"}}
            ]}}]}
            """.trimIndent()
        val toolChunk = RemoteAiResponseParser.parseChunk(toolDelta)
        assertEquals(2, toolChunk.toolCalls.size)
        assertEquals(0, toolChunk.toolCalls[0].index)
        assertEquals("call_9", toolChunk.toolCalls[0].id)
        assertEquals("search", toolChunk.toolCalls[0].name)
        assertEquals("{\"q\":", toolChunk.toolCalls[0].argumentsDelta)
        assertEquals(0, toolChunk.toolCalls[1].index)
        assertEquals("", toolChunk.toolCalls[1].id)
        assertEquals("", toolChunk.toolCalls[1].name)
        assertEquals("null", toolChunk.toolCalls[1].argumentsDelta)
    }

    @Test
    fun usageOnlyChunkWithoutChoicesStillExposesUsage() {
        val data = """{"choices":[],"usage":{"prompt_tokens":7,"completion_tokens":2}}"""
        val chunk = RemoteAiResponseParser.parseChunk(data)
        assertEquals(7, chunk.usage.promptTokens)
        assertEquals(2, chunk.usage.completionTokens)
        assertEquals("", chunk.content)
        assertTrue(chunk.toolCalls.isEmpty())
        assertFalse(chunk.malformed)
    }

    @Test
    fun streamingErrorBodyIsCarriedOutEvenWhenThereAreNoChoices() {
        val data = """{"error":{"message":"reasoning_effort is not supported"}}"""
        val chunk = RemoteAiResponseParser.parseChunk(data)
        assertEquals("reasoning_effort is not supported", chunk.error)
        assertEquals("", chunk.content)
        assertFalse(chunk.malformed)
    }

    @Test
    fun malformedChunkIsMarkedRatherThanThrown() {
        val chunk = RemoteAiResponseParser.parseChunk("not-json")
        assertTrue(chunk.malformed)
        assertEquals("", chunk.content)
        assertTrue(chunk.toolCalls.isEmpty())
        assertEquals("", RemoteAiResponseParser.parseChunk("""{"choices":[{"delta":{}}]}""").content)
    }

    @Test
    fun parseUsageRecognizesAllCacheAndReasoningShapes() {
        val none = RemoteAiResponseParser.parseUsage(null)
        assertEquals(AiTokenUsage.NONE, none)
        assertFalse(none.hasData)

        fun usageOf(json: String): AiTokenUsage = RemoteAiResponseParser.parseUsage(Json.parseToJsonElement(json).jsonObject)

        val openaiDetails =
            usageOf("""{"prompt_tokens":100,"completion_tokens":20,"prompt_tokens_details":{"cached_tokens":40},"completion_tokens_details":{"reasoning_tokens":8}}""")
        assertEquals(100, openaiDetails.promptTokens)
        assertEquals(20, openaiDetails.completionTokens)
        assertEquals(40, openaiDetails.cachedTokens)
        assertEquals(8, openaiDetails.reasoningTokens)

        assertEquals(55, usageOf("""{"prompt_tokens":100,"prompt_cache_hit_tokens":55}""").cachedTokens)
        assertEquals(33, usageOf("""{"prompt_tokens":100,"cached_tokens":33}""").cachedTokens)
        assertEquals(22, usageOf("""{"prompt_tokens":100,"cache_read_input_tokens":22}""").cachedTokens)
        assertEquals(9, usageOf("""{"completion_tokens":3,"reasoning_tokens":9}""").reasoningTokens)
        // 缓存命中不累加，优先取第一个 >0 的写法；超过输入总量时收敛到输入总量
        assertEquals(40, usageOf("""{"prompt_tokens":100,"prompt_tokens_details":{"cached_tokens":40},"cached_tokens":70}""").cachedTokens)
        assertEquals(100, usageOf("""{"prompt_tokens":100,"cached_tokens":150}""").cachedTokens)
        assertEquals(0, usageOf("""{"prompt_tokens":-5,"cached_tokens":5}""").cachedTokens)
        assertEquals(0, usageOf("""{"prompt_tokens":10,"prompt_cache_hit_tokens":0,"cached_tokens":0,"cache_read_input_tokens":0}""").cachedTokens)
        assertEquals(0, usageOf("""{"prompt_tokens":"bad"}""").promptTokens)
    }

    @Test
    fun toolCallBuilderAccumulatesStreamingArguments() {
        val builder = RemoteAiResponseParser.ToolCallBuilder()
        builder.id = "call_1"
        builder.name = "read"
        builder.arguments.append("{\"a\":")
        builder.arguments.append("1}")
        val call = builder.toCall()
        assertEquals("call_1", call.id)
        assertEquals("read", call.name)
        assertEquals("{\"a\":1}", call.arguments)
        val empty = RemoteAiResponseParser.ToolCallBuilder().toCall()
        assertEquals("", empty.id)
        assertEquals("", empty.name)
        assertEquals("", empty.arguments)
        assertEquals(RemoteAiResponseParser.Chunk.EMPTY, RemoteAiResponseParser.Chunk("", emptyList()))
    }
}
