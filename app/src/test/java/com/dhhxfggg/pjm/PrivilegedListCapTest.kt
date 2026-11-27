package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.shizuku.FileServerMain
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 特权通道单目录列取的上限。
 *
 * 不设上限时，一个几万条目的目录会被拼成一条巨大的响应：
 *  - 内置服务走文件队列，响应是整块字符串；
 *  - AIDL 通道回传 Array<String>，超过 Binder 1MB 事务上限会抛 TransactionTooLarge。
 * 两种表现都是「目录列不出来」，但日志里看不出原因。
 */
class PrivilegedListCapTest {
    @Test
    fun listCapIsBoundedAndBelowWalkCap() {
        // walk 是整棵树一次取（20000 条），单目录上限必须更小，否则单层大目录仍会炸
        assertTrue(FileServerMain.LIST_MAX_ENTRIES > 0)
        assertTrue("单目录上限应明显小于整树上限", FileServerMain.LIST_MAX_ENTRIES < 20000)
    }

    @Test
    fun requestFileNameRequiresTxtSuffix() {
        // 与上限无关但同属协议边界：只认 .txt，临时文件不会被当成请求
        assertTrue(FileServerMain.isRequestFileName("req_1.txt"))
        assertFalse(FileServerMain.isRequestFileName("req_1.tmp"))
    }
}
