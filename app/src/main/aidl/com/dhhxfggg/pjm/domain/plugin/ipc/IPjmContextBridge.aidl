package com.dhhxfggg.pjm.domain.plugin.ipc;

/**
 * 主进程 PjmPluginContext 能力的跨进程回调桥。
 * 由主进程实现并传给 :plugin 进程，插件在远端进程里通过这些接口间接访问网络与私有存储，
 * 因此 allowHosts、HTTPS、凭据隔离等规则依然由主进程强制执行。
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
}
