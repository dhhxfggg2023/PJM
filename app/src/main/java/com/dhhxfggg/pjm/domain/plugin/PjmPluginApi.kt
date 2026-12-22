package com.dhhxfggg.pjm.domain.plugin

import androidx.annotation.Keep

/**
 * 通用插件宿主的**稳定二进制边界**。
 *
 * ### 为什么是这几个接口而不是 Kotlin 类型
 * 插件包由本机工具链单独编译成 DEX，运行时经 [dalvik.system.DexClassLoader] 加载。
 * Release 构建启用 R8，会重命名 `AiRequest`、`Json`、`OkHttpClient`、Kotlin 函数类型……
 * 如果边界上出现这些类型，插件按源码类名调用宿主时必然 `NoClassDefFoundError`。
 * 所以边界只由下面的接口 + `String` / `int` / `boolean` / `byte[]` 组成，
 * 由 [PjmPluginRuntimeBoundary] 与 `proguard-rules.pro` 的精确 keep 规则一起钉住。
 *
 * ### 协议：一次调用一个方法名 + 一个 JSON 参数对象
 * 插件入口是 [PjmPluginEntry.create]（静态方法，由宿主反射调用），
 * 返回一个 [PjmPlugin]。此后所有交互都走 [PjmPlugin.call]：
 *  - 宿主 → 插件：`call(method, argsJson)`；
 *  - 插件 → 宿主：`context.call(method, argsJson)`。
 * 方法名与字段由 [PjmPluginProtocol] 集中定义；两边都不允许出现对方不认识的必填字段。
 *
 * ### 不把这些放进边界
 * 不传 Context、不传 OkHttpClient、不传 JsonElement、不传 Kotlin lambda ——
 * 插件要网络就走 `http.request`，要存东西就走 `store.*`，要流式输出就走 `stream.*`。
 */
@Keep
interface PjmPlugin {
    /** 一次同步调用；返回 JSON 文本。失败时抛异常或返回 `{"ok":false,...}`，由宿主兜住。 */
    @Keep
    fun call(
        method: String,
        argsJson: String,
    ): String

    /** 宿主卸载插件时调用一次；用于释放插件自己持有的资源。 */
    @Keep
    fun close() {}
}

/**
 * 插件入口：宿主通过反射找 `public static PjmPlugin create(PjmPluginContext)`。
 *
 * 必须是 Java 风格签名（参数只有宿主 API 接口），否则 R8 改名后反射找不到。
 */
@Keep
interface PjmPluginEntry {
    @Keep
    fun create(context: PjmPluginContext): PjmPlugin
}

/**
 * 宿主提供给插件的全部能力。
 *
 * 每个方法都只收发字符串/字节，插件不接触宿主内部对象；
 * 返回值一律是 JSON 文本（或明确的成功/失败布尔）。
 */
@Keep
interface PjmPluginContext {
    /** 本插件 id（与 manifest 一致） */
    @Keep
    fun pluginId(): String

    /** 发起一次阻塞 HTTP 请求（宿主代发，插件不自带网络库）。参数与返回值见 [PjmPluginProtocol]。 */
    @Keep
    fun httpRequest(requestJson: String): String

    /** 流式 HTTP：每收到一段 SSE data 回调一次 [PjmStreamSink.onEvent]，返回最终结果 JSON。 */
    @Keep
    fun httpStream(
        requestJson: String,
        sink: PjmStreamSink,
    ): String

    /** 插件私有 KV：读一个值，没有返回 null。 */
    @Keep
    fun storeGet(key: String): String?

    /** 插件私有 KV：写一个值（敏感值由宿主加密后落盘）。返回是否成功。 */
    @Keep
    fun storePut(
        key: String,
        value: String,
    ): Boolean

    /** 插件私有 KV：删除一个值。 */
    @Keep
    fun storeRemove(key: String)

    /** 写一行诊断日志（不含任何凭据）。 */
    @Keep
    fun log(
        level: String,
        message: String,
    )

    /**
     * 流式输出回调：把一段正文增量、推理增量或状态交给宿主。
     *
     * `eventJson` 形如 `{"type":"text","text":"..."}`、`{"type":"reasoning","text":"..."}`、
     * `{"type":"tool_delta","id":"...","argumentsDelta":"..."}`。
     * 只在一次 `chat.stream` 调用期间有效；没有活动流时调用是无害的空操作。
     */
    @Keep
    fun emit(eventJson: String): String
}

/**
 * 流式回调接收器：插件处理每个 SSE `data:` 负载并回传要交给宿主的结果。
 *
 * `onEvent` 返回 JSON：`{"ok":true,"done":true|false}` 或 `{"ok":false,"error":"..."}`。
 * `done=true` 表示插件已产出最终结果（例如已见到 `message_stop`），宿主可以停止读取。
 */
@Keep
interface PjmStreamSink {
    @Keep
    fun onEvent(
        eventName: String,
        dataJson: String,
    ): String
}

/**
 * 宿主/插件共用协议常量。放在宿主侧公开，插件侧复制同一份字符串。
 *
 * 这些字符串是契约的一部分：改名等于破坏已编译的插件包。
 */
object PjmPluginProtocol {
    /** 插件 manifest 文件名；导入的 `.pjmplugin` 必须是包含它的 zip。 */
    const val MANIFEST_FILE = "plugin.json"

    /** 插件入口类名（manifest 的 entryClass 字段）。 */
    const val DEFAULT_ENTRY_CLASS = "pjm.plugin.Entry"

    /** 插件包扩展名。 */
    const val PACKAGE_EXTENSION = ".pjmplugin"

    /** 入口类里由宿主反射调用的静态工厂方法名。 */
    const val ENTRY_FACTORY = "create"

    // ---- 宿主 → 插件的方法名 ----
    const val PLUGIN_DESCRIBE = "describe"
    const val PLUGIN_CAPABILITIES = "capabilities"
    const val PLUGIN_AUTH_STATUS = "auth.status"
    const val PLUGIN_AUTH_BEGIN = "auth.begin"
    const val PLUGIN_AUTH_POLL = "auth.poll"
    const val PLUGIN_AUTH_LOGOUT = "auth.logout"

    /** 账号池：列出已登录账号及当前生效账号 */
    const val PLUGIN_AUTH_ACCOUNTS = "auth.accounts"

    /** 账号池：切换当前生效账号 */
    const val PLUGIN_AUTH_SELECT = "auth.select"

    /** 账号池：移除一个账号 */
    const val PLUGIN_AUTH_REMOVE = "auth.remove"
    const val PLUGIN_MODELS_FETCH = "models.fetch"

    /** 积分余额（可选能力：插件未实现时返回 ok:false，宿主不展示积分行） */
    const val PLUGIN_CREDITS_FETCH = "credits.fetch"
    const val PLUGIN_CHAT = "chat.stream"
    const val PLUGIN_TEST = "chat.test"

    // ---- 插件 → 宿主的方法名 ----
    const val HOST_HTTP_REQUEST = "http.request"
    const val HOST_HTTP_STREAM = "http.stream"
    const val HOST_STORE_GET = "store.get"
    const val HOST_STORE_PUT = "store.put"
    const val HOST_STORE_REMOVE = "store.remove"
    const val HOST_LOG = "log"
}
