package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具数据边界标记的测试。
 *
 * ### 为什么开始标记也要带盐
 *
 * 模型常见的伪造手法是输出一个「像边界开始」的标记加伪造内容，
 * 骗模型把后续的真实工具输出当成它自己的延续。
 * 结束标记带盐就够了吗？不够 —— 只要开始标记是公开常量，
 * 这个手法就是免费的：任何读过 system prompt 的人都知道它长什么样。
 *
 * 两个标记必须**同样**不可猜，边界才对称。
 */
class ToolEnvelopeMarkerTest {
    @Test
    fun beginMarkerIsNotAFixedPublicLiteral() {
        assertTrue(
            "开始标记不能是公开可猜的固定字面量，实际: ${ToolEnvelope.BEGIN_MARKER}",
            !ToolEnvelope.BEGIN_MARKER.contains("<<<PJM_DATA_BEGIN>>>"),
        )
    }

    @Test
    fun beginAndEndMarkersShareTheSameSalt() {
        // 两者必须成对：模型看到的声明里给出的开始标记与结束标记要能对上。
        val salt = ToolEnvelope.BEGIN_MARKER.substringAfter("BEGIN_").substringBefore(">>>")
        assertTrue(
            "结束标记必须带同一个盐，实际 begin=${ToolEnvelope.BEGIN_MARKER} end=${ToolEnvelope.END_MARKER}",
            ToolEnvelope.END_MARKER.contains(salt),
        )
    }

    @Test
    fun markersAreSymmetricInShape() {
        assertTrue(ToolEnvelope.BEGIN_MARKER.startsWith("<<<PJM_DATA_BEGIN_"))
        assertTrue(ToolEnvelope.BEGIN_MARKER.endsWith(">>>"))
        assertTrue(ToolEnvelope.END_MARKER.startsWith("<<<PJM_DATA_END_"))
        assertTrue(ToolEnvelope.END_MARKER.endsWith(">>>"))
    }

    @Test
    fun instructionContainsBothRealMarkers() {
        // 声明里必须写出**真实的**标记：只说「结束标记」的话，
        // 模型看到的声明与实际包裹的标记对不上，边界声明形同虚设。
        val instruction = ToolEnvelope.instruction()
        assertTrue("声明必须含真实的开始标记", instruction.contains(ToolEnvelope.BEGIN_MARKER))
        assertTrue("声明必须含真实的结束标记", instruction.contains(ToolEnvelope.END_MARKER))
    }

    @Test
    fun envelopeTextIsWrappedWithBothMarkers() {
        val envelope =
            ToolEnvelope.Ok(
                toolName = "read_cabinet_file",
                payload = kotlinx.serialization.json.JsonPrimitive("正文"),
            )
        assertTrue(envelope.text.startsWith(ToolEnvelope.BEGIN_MARKER))
        assertTrue(envelope.text.endsWith(ToolEnvelope.END_MARKER))
    }

    @Test
    fun deniedEnvelopeIsAlsoWrapped() {
        val envelope = ToolEnvelope.Denied(toolName = "delete_cabinet_file", reason = "不允许删除")
        assertTrue(envelope.text.startsWith(ToolEnvelope.BEGIN_MARKER))
        assertTrue(envelope.text.endsWith(ToolEnvelope.END_MARKER))
    }

    @Test
    fun differentToolEnvelopesShareTheSameMarker() {
        // 同一轮里所有工具信封必须用同一对标记，否则模型会以为边界在中间断开了。
        val a = ToolEnvelope.Ok("a", kotlinx.serialization.json.JsonPrimitive("x"))
        val b = ToolEnvelope.Ok("b", kotlinx.serialization.json.JsonPrimitive("y"))
        // 第一行是「标记 + 工具名」，工具名不同所以整行不同；
        // 但标记本身必须一致。
        assertTrue(a.text.startsWith(ToolEnvelope.BEGIN_MARKER))
        assertTrue(b.text.startsWith(ToolEnvelope.BEGIN_MARKER))
        assertNotEquals("两个不同工具的信封内容应当不同", a.text, b.text)
    }
}
