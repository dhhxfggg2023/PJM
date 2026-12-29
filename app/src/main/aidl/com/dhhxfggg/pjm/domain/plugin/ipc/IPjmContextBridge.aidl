package com.dhhxfggg.pjm.domain.plugin.ipc;

import android.os.IBinder;

/**
 * 主进程 PjmPluginContext 能力的跨进程回调桥。
 * 由主进程实现并传给 :plugin 进程，插件在远端进程里通过这些接口间接访问网络与私有存储，
 * 因此 allowHosts、HTTPS、凭据隔离等规则依然由主进程强制执行。
 * 分片回调（readArgsChunk / releaseResult）同样由主进程实现：隔离进程无法读主进程的 cacheDir。
 */
interface IPjmContextBridge {
    String pluginId();

    String httpRequest(String requestJson);

    String httpStream(String requestJson, IBinder sseListenerBinder);

    String storeGet(String key);

    boolean storePut(String key, String value);

    void storeRemove(String key);

    void log(String level, String message);

    String emit(String eventJson);

    /** 按字符偏移读取主进程内存中的大参数分片，不碰文件系统 */
    String readArgsChunk(int offset, int maxChars);

    /** 主进程读完 res: 引用后通知远端释放对应结果 */
    void releaseResult(String token);
}
