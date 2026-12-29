package com.dhhxfggg.pjm.domain.plugin.ipc;

/**
 * 独立插件进程（:plugin / isolatedProcess）暴露给主进程的服务接口。
 * 所有返回值都是 JSON 字符串，避免自定义 Parcelable 与 R8 混淆耦合。
 */
interface IPjmRemoteHost {
    /** :plugin 进程的真实 PID（用于超时熔断时由主进程 killProcess 物理清理） */
    int remotePid();

    /**
     * 预加载 / 热替换一个插件：manifest 为 plugin.json 原文，hostBinder 为 IPjmContextBridge 的 IBinder，
     * dexFds 为主进程以只读方式传入的 DEX 文件描述符数组（与 manifest.dexFiles 顺序一致；
     * 隔离进程无应用 UID，不能直接读 filesDir，必须经此在内存中装载）。
     * 返回 JSON：{"ok":true} 或 {"ok":false,"ui":"...","error":"..."}。
     */
    String openPlugin(String manifestJson, IBinder hostBinder, in ParcelFileDescriptor[] dexFds);

    /**
     * 调用插件方法。大参数/大结果不落盘，按 RemoteIpcPayload 的 chunk:/res: 引用经
     * [IPjmContextBridge] 分片回调传递。
     * 返回格式：内联 JSON envelope 或 "res:<token>:<length>" 引用。
     */
    String invokePlugin(String pluginId, String method, String argsPayload, IBinder hostBinder);

    /** 主进程读取隔离进程登记的大结果分片；未知 token 返回空串，读取完必须 releaseResult */
    String readResultChunk(String token, int offset, int maxChars);

    /** 释放隔离进程登记的大结果，避免大输出长期占用插件进程内存 */
    void releaseResult(String token);

    /** 卸载指定插件实例并关闭远端资源 */
    void closePlugin(String pluginId);
}
