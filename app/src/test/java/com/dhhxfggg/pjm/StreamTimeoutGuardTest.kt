package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 流式 AI 请求读超时守卫：thinking 模型的超长推理不能被 120s 掐断。
 */
class StreamTimeoutGuardTest {
    @Test
    fun streamReadTimeoutIsRelaxedForLongThinking() {
        val source = File("src/main/java/com/dhhxfggg/pjm/domain/ai/RemoteAiProvider.kt").readText(Charsets.UTF_8)
        assertTrue("不得再用 120s 读超时掐断长推理", !source.contains("readTimeout(120, TimeUnit.SECONDS)"))
        assertTrue("流式读超时必须放宽到分钟级", source.contains("readTimeout(10, TimeUnit.MINUTES)"))
    }
}
