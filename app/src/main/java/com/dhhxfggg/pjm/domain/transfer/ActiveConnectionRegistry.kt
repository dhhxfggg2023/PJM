package com.dhhxfggg.pjm.domain.transfer

import java.io.Closeable
import java.net.HttpURLConnection
import java.util.Collections

/**
 * 正在阻塞读写的连接登记表（HTTP 上传 / 取回用的 [HttpURLConnection]）。
 *
 * 这类请求卡在 socket 的 write/read 上时只置取消标志没用：要等当前块写完或读超时。
 * 登记实际在用的连接，[abortAll] 直接关掉它们，阻塞调用立刻以异常退出。
 */
internal class ActiveConnectionRegistry {
    private val active = Collections.synchronizedSet(mutableSetOf<Closeable>())

    /** 登记一条正在使用的连接，返回原连接便于 finally 里配对注销 */
    fun <T : Closeable> track(conn: T): T {
        active.add(conn)
        return conn
    }

    fun untrack(conn: Closeable?) {
        if (conn != null) active.remove(conn)
    }

    /** 关闭并清空当前登记的所有连接 */
    fun abortAll() {
        val snapshot = synchronized(active) { active.toList() }
        active.clear()
        for (c in snapshot) runCatching { c.close() }
    }
}

/** 把 [HttpURLConnection.disconnect] 适配成 [Closeable]，供 [ActiveConnectionRegistry] 立即断开阻塞中的连接 */
internal class DisconnectableHttpConnection(
    private val connection: HttpURLConnection,
) : Closeable {
    override fun close() {
        runCatching { connection.disconnect() }
    }
}
