package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.OperationQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OperationQueueTest {
    @Test
    fun queuedRequestsAreExecutedInFifoOrder() {
        val q = OperationQueue()
        val order = mutableListOf<String>()
        q.enqueue("store") { order += "B" }
        q.enqueue("store") { order += "C" }
        assertEquals(2, q.pendingCount("store"))
        q.takeNextIfAny("store")!!.invoke()
        q.takeNextIfAny("store")!!.invoke()
        assertNull(q.takeNextIfAny("store"))
        assertEquals(listOf("B", "C"), order)
    }

    @Test
    fun differentTaskIdsAreIndependent() {
        val q = OperationQueue()
        val order = mutableListOf<String>()
        q.enqueue("store") { order += "store2" }
        q.enqueue("encrypt") { order += "enc2" }
        q.enqueue("store") { order += "store3" }
        while (true) {
            val next = q.takeNextIfAny("store") ?: break
            next.invoke()
        }
        assertEquals(listOf("store2", "store3"), order)
        q.takeNextIfAny("encrypt")!!.invoke()
        assertEquals(listOf("store2", "store3", "enc2"), order)
    }
}
