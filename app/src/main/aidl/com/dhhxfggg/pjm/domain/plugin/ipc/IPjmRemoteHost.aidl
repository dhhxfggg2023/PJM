package com.dhhxfggg.pjm.domain.plugin.ipc;

/**
 * 独立插件进程（:plugin）暴露给主进程的服务接口。
 * 所有返回值都是 JSON 字符串，避免自定义 Parcelable 与 R8 混淆耦合。
 */
interface IPjmRemoteHost {
    /** :plugin 进程的真实 PID（用于超时熔断时由主进程 killProcess 物理清理） */
    int remotePid();

    /**
     * 预加载 / 热替换一个插件：manifest 为 plugin.json 原文，hostBinder 为 IPjmContextBridge 的 IBinder。
     * 返回 JSON：{"ok":true} 或 {"ok":false,"errorCode":"...","detail":"..."}。
     */
    String openPlugin(String manifestJson, IBinder hostBinder);

    /**
     * 调用插件方法。payload 超过内联上限时通过临时文件传递（见 RemoteIpcEnvelope）。
     * argsPayload 格式：内联 JSON，或 "file:<绝对路径>"。
     * 返回格式同（"file:<路径>" 或内联 JSON envelope：{"ok":true,"result":"..."} / {"ok":false,"error":"..."}）。
     */
    String invokePlugin(String pluginId, String method, String argsPayload, IBinder hostBinder);

    /** 卸载指定插件实例并关闭远端资源 */
    void closePlugin(String pluginId);
}
