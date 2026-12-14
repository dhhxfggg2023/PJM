package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.capability.AppActionResult
import com.dhhxfggg.pjm.domain.transfer.TransferServerAction
import com.dhhxfggg.pjm.domain.transfer.TransferServerControl
import com.dhhxfggg.pjm.domain.transfer.TransferServerState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 传输服务能力：参数校验、状态读取、执行结果都走同一个 control。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TransferServerActionTest {
    private class FakeControl : TransferServerControl {
        private val _state = MutableStateFlow(TransferServerState())
        override val state: StateFlow<TransferServerState> = _state
        var lastEnabled: Boolean? = null
        var failWith: String? = null

        override suspend fun setEnabled(enabled: Boolean): String? {
            lastEnabled = enabled
            failWith?.let { return it }
            _state.value = _state.value.copy(running = enabled, port = if (enabled) 8787 else 0)
            return null
        }
    }

    @Test
    fun enablingCallsControlAndReturnsState() =
        runBlocking {
            val control = FakeControl()
            val result = TransferServerAction(control).execute(mapOf("enabled" to JsonPrimitive(true)))
            assertTrue("result=$result", result is AppActionResult.Ok)
            assertEquals(true, control.lastEnabled)
            assertEquals(true, control.state.value.running)
            assertTrue((result as AppActionResult.Ok).message.contains("开启"))
        }

    @Test
    @Config(sdk = [29])
    fun legacyAndroidRequiresExplicitRiskConfirmation() =
        runBlocking {
            val control = FakeControl()
            val result = TransferServerAction(control).execute(mapOf("enabled" to JsonPrimitive(true)))
            assertTrue("result=$result", result is AppActionResult.Failed)
            assertEquals(null, control.lastEnabled)
        }

    @Test
    fun controlFailureIsReturnedAsFailure() =
        runBlocking {
            val control = FakeControl().apply { failWith = "端口被占用" }
            val result = TransferServerAction(control).execute(mapOf("enabled" to JsonPrimitive(true)))
            assertEquals("端口被占用", (result as AppActionResult.Failed).message)
        }

    @Test
    fun invalidArgumentIsRejectedBeforeControl() =
        runBlocking {
            val control = FakeControl()
            val result = TransferServerAction(control).execute(mapOf("enabled" to JsonPrimitive("yes")))
            assertTrue("result=$result", result is AppActionResult.Failed)
            assertEquals(null, control.lastEnabled)
        }
}
