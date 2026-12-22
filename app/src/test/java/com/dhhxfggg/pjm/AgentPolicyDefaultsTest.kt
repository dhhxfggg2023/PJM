package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 新装应用（策略 DataStore 里一个键都没有）时，四档授权必须是「每次询问」：
 * 任何工具调用都会弹审批卡等用户当场决定，而不是直接拒绝导致工具全不可用。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AgentPolicyDefaultsTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun freshInstallDefaultsToAskForEveryScope() =
        runBlocking {
            val policy = AgentPolicyStore(context).load()
            assertEquals(AgentPolicy.Access.Ask, policy.read)
            assertEquals(AgentPolicy.Access.Ask, policy.modify)
            assertEquals(AgentPolicy.Access.Ask, policy.delete)
            assertEquals(AgentPolicy.Access.Ask, policy.search)
        }

    @Test
    fun savedPolicyStillOverridesDefaults() =
        runBlocking {
            val store = AgentPolicyStore(context)
            store.save(AgentPolicy(read = AgentPolicy.Access.Allow, modify = AgentPolicy.Access.Deny))
            val policy = store.load()
            assertEquals(AgentPolicy.Access.Allow, policy.read)
            assertEquals(AgentPolicy.Access.Deny, policy.modify)
            assertEquals(AgentPolicy.Access.Ask, policy.delete)
        }
}
