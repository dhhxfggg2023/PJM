#include <jni.h>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <limits>
#include <stdexcept>
#include <string>
#include <vector>

#include "quickjs/quickjs.h"

/**
 * QuickJS 沙箱的 JNI 桥。
 *
 * 这是「铁盒子」的地基：脚本只有纯计算能力，拿不到文件、网络、进程、
 * eval/Function（用 JS_NewContextRaw 按需装配 intrinsic，再把这两个全局删掉）。
 * 内存上限、栈上限、墙钟中断三重硬限；任何一项触发都会终止求值。
 *
 * 不链接 quickjs-libc.c —— 那会带进文件系统/进程/标准 IO。
 *
 * 唯一的出口是 http.request，且只在调用方显式创建 bridge 时才装。
 * 它的安全判定（白名单/逐跳重定向/体积预算）全部在 Kotlin 侧，
 * 这里只做参数转交 —— 见 SandboxHttpPolicy 与 SandboxHttpFetcher。
 */

namespace {

struct EvalLimits {
    int64_t deadlineNs = 0;
    int interrupted = 0;
};

int interruptCallback(JSRuntime*, void* opaque) {
    auto* limits = static_cast<EvalLimits*>(opaque);
    if (!limits) return 0;
    const auto now = std::chrono::steady_clock::now().time_since_epoch();
    const auto ns = std::chrono::duration_cast<std::chrono::nanoseconds>(now).count();
    if (ns >= limits->deadlineNs) {
        limits->interrupted = 1;
        return 1;
    }
    return 0;
}

// GetStringUTFChars 产生 modified UTF-8（增补字符用 6 字节代理对），
// QuickJS 要标准 UTF-8。这里显式从 UTF-16 转换，避免 emoji 让脚本变味。
/** 追加一个 UTF-16 码元；超出 char16_t 的码点拆成代理对。 */
void appendUtf16(std::vector<jchar>& out, uint32_t cp) {
    if (cp <= 0xFFFF) {
        out.push_back(static_cast<jchar>(cp));
    } else {
        cp -= 0x10000;
        out.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
        out.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
    }
}

/**
 * 标准 UTF-8 -> UTF-16，供 JNI NewString 使用。
 * NewStringUTF 收的是 modified UTF-8：标准 UTF-8 的 4 字节 emoji 会被它当成非法字节，
 * 内嵌 NUL 也会被截断。这里显式解码，非法序列用 U+FFFD 保守替换，长度由调用方给出。
 */
jstring utf8ToJString(JNIEnv* env, const char* data, size_t length) {
    if (!env) return nullptr;
    if (!data || length == 0) return env->NewString(nullptr, 0);
    if (length > static_cast<size_t>(INT32_MAX)) length = static_cast<size_t>(INT32_MAX);

    std::vector<jchar> chars;
    chars.reserve(length);
    const auto* bytes = reinterpret_cast<const unsigned char*>(data);
    size_t i = 0;
    while (i < length) {
        const unsigned char first = bytes[i];
        size_t needed = 0;
        uint32_t cp = 0;
        if (first < 0x80) {
            cp = first;
            needed = 1;
        } else if ((first & 0xE0) == 0xC0) {
            cp = first & 0x1Fu;
            needed = 2;
        } else if ((first & 0xF0) == 0xE0) {
            cp = first & 0x0Fu;
            needed = 3;
        } else if ((first & 0xF8) == 0xF0) {
            cp = first & 0x07u;
            needed = 4;
        } else {
            appendUtf16(chars, 0xFFFD);
            ++i;
            continue;
        }
        bool valid = length - i >= needed;
        for (size_t j = 1; valid && j < needed; ++j) {
            const unsigned char next = bytes[i + j];
            if ((next & 0xC0) != 0x80) {
                valid = false;
            } else {
                cp = (cp << 6) | (next & 0x3Fu);
            }
        }
        if (valid && ((needed == 2 && cp < 0x80) ||
                      (needed == 3 && cp < 0x800) ||
                      (needed == 4 && cp < 0x10000) ||
                      cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF))) {
            valid = false;
        }
        if (!valid) {
            // 只吞掉引领字节，下一个字节重新按引领字节判断，避免吞掉有效后续文本。
            appendUtf16(chars, 0xFFFD);
            ++i;
            continue;
        }
        appendUtf16(chars, cp);
        i += needed;
    }
    return env->NewString(chars.data(), static_cast<jsize>(chars.size()));
}

/** std::string 版本；长度取自 size()，因此内嵌 NUL 不会截断。 */
jstring utf8ToJString(JNIEnv* env, const std::string& value) {
    return utf8ToJString(env, value.data(), value.size());
}

std::string utf16ToUtf8(const jchar* chars, jsize length) {
    std::string out;
    out.reserve(static_cast<size_t>(length) * 2);
    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < length) {
            const uint32_t lo = chars[i + 1];
            if (lo >= 0xDC00 && lo <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                ++i;
            }
        }
        if (cp < 0x80) {
            out.push_back(static_cast<char>(cp));
        } else if (cp < 0x800) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    return out;
}

std::string jsonEscape(const char* data, size_t len, size_t cap) {
    std::string out;
    const size_t limit = len < cap ? len : cap;
    out.reserve(limit + 16);
    for (size_t i = 0; i < limit; ++i) {
        const unsigned char c = static_cast<unsigned char>(data[i]);
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    static const char hex[] = "0123456789abcdef";
                    out += "\\u00";
                    out.push_back(hex[c >> 4]);
                    out.push_back(hex[c & 0xF]);
                } else {
                    out.push_back(static_cast<char>(c));
                }
        }
    }
    if (limit < len) out += "...";
    return out;
}

constexpr size_t MAX_OUTPUT_BYTES = 64 * 1024;

/** 一次求值里跨 native/Kotlin 边界的调用上下文 */
struct HostBridge {
    JavaVM* vm = nullptr;
    jobject bridge = nullptr;  // GlobalRef -> Kotlin 侧 HostHttpBridge
    jmethodID requestMethod = nullptr;
    jobject capability = nullptr;  // GlobalRef -> Kotlin 侧 HostCapabilityBridge
    jmethodID callMethod = nullptr;
};

/** 把 JS 值转成 UTF-8 字符串；失败时返回空串 */
std::string jsToString(JSContext* ctx, JSValueConst value) {
    size_t len = 0;
    const char* text = JS_ToCStringLen(ctx, &len, value);
    if (!text) return std::string();
    std::string out(text, len);
    JS_FreeCString(ctx, text);
    return out;
}

/** http.request(url, {method, headers, body}) -> 宿主返回的 JSON 对象 */
JSValue jsHttpRequest(JSContext* ctx, JSValueConst, int argc, JSValueConst* argv) {
    auto* bridge = static_cast<HostBridge*>(JS_GetContextOpaque(ctx));
    if (!bridge || !bridge->bridge) {
        return JS_ThrowTypeError(ctx, "host bridge unavailable");
    }
    if (argc < 1) return JS_ThrowTypeError(ctx, "http.request(url) needs a url");

    const std::string url = jsToString(ctx, argv[0]);
    std::string method = "GET";
    std::string body;
    bool hasBody = false;
    std::string headersJson = "{}";

    if (argc >= 2 && JS_IsObject(argv[1])) {
        JSValue m = JS_GetPropertyStr(ctx, argv[1], "method");
        if (!JS_IsUndefined(m) && !JS_IsNull(m)) method = jsToString(ctx, m);
        JS_FreeValue(ctx, m);

        JSValue b = JS_GetPropertyStr(ctx, argv[1], "body");
        if (!JS_IsUndefined(b) && !JS_IsNull(b)) {
            body = jsToString(ctx, b);
            hasBody = true;
        }
        JS_FreeValue(ctx, b);

        JSValue h = JS_GetPropertyStr(ctx, argv[1], "headers");
        if (JS_IsObject(h)) {
            JSValue stringified = JS_JSONStringify(ctx, h, JS_UNDEFINED, JS_UNDEFINED);
            if (!JS_IsException(stringified) && !JS_IsUndefined(stringified)) {
                headersJson = jsToString(ctx, stringified);
            }
            JS_FreeValue(ctx, stringified);
        }
        JS_FreeValue(ctx, h);
    }

    JNIEnv* env = nullptr;
    if (bridge->vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || !env) {
        return JS_ThrowTypeError(ctx, "no JNI env");
    }

    std::vector<jstring> localRefs;
    auto track = [&](jstring value) {
        if (value) localRefs.push_back(value);
        return value;
    };
    jstring jUrl = track(utf8ToJString(env, url));
    jstring jMethod = track(utf8ToJString(env, method));
    jstring jHeaders = track(utf8ToJString(env, headersJson));
    jstring jBody = hasBody ? track(utf8ToJString(env, body)) : nullptr;

    jstring result = nullptr;
    try {
        result = static_cast<jstring>(
            env->CallObjectMethod(bridge->bridge, bridge->requestMethod, jUrl, jMethod, jHeaders, jBody));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            result = nullptr;
        }
    } catch (const std::exception&) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        result = nullptr;
    }

    std::string payload = "{}";
    if (result) {
        const jchar* chars = env->GetStringChars(result, nullptr);
        if (chars) {
            payload = utf16ToUtf8(chars, env->GetStringLength(result));
            env->ReleaseStringChars(result, chars);
        }
        env->DeleteLocalRef(result);
    }

    for (jstring ref : localRefs) env->DeleteLocalRef(ref);

    // 把宿主返回的 JSON 解析成真正的对象，脚本才能直接取字段
    JSValue parsed = JS_ParseJSON(ctx, payload.c_str(), payload.size(), "<http>");
    if (JS_IsException(parsed)) {
        JS_FreeValue(ctx, JS_GetException(ctx));
        return JS_NewStringLen(ctx, payload.c_str(), payload.size());
    }
    return parsed;
}

/** pjm.__call(method, argsJson) -> 宿主能力总线返回的 JSON 对象（单点转发，路由/权限都在 Kotlin） */
JSValue jsPjmCall(JSContext* ctx, JSValueConst, int argc, JSValueConst* argv) {
    auto* bridge = static_cast<HostBridge*>(JS_GetContextOpaque(ctx));
    if (!bridge || !bridge->capability || !bridge->callMethod) {
        return JS_ThrowTypeError(ctx, "host capability bridge unavailable");
    }
    if (argc < 1) return JS_ThrowTypeError(ctx, "pjm.__call(method, argsJson) needs a method");
    const std::string method = jsToString(ctx, argv[0]);
    std::string argsJson = "{}";
    if (argc >= 2) {
        JSValue a = argv[1];
        if (JS_IsString(a)) {
            argsJson = jsToString(ctx, a);
        } else if (!JS_IsUndefined(a) && !JS_IsNull(a)) {
            JSValue stringified = JS_JSONStringify(ctx, a, JS_UNDEFINED, JS_UNDEFINED);
            if (JS_IsException(stringified)) {
                JS_FreeValue(ctx, JS_GetException(ctx));
                return JS_ThrowTypeError(ctx, "pjm.__call args must be JSON-serializable");
            }
            if (!JS_IsUndefined(stringified)) argsJson = jsToString(ctx, stringified);
            JS_FreeValue(ctx, stringified);
        }
    }

    JNIEnv* env = nullptr;
    if (bridge->vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || !env) {
        return JS_ThrowTypeError(ctx, "no JNI env");
    }

    std::vector<jstring> localRefs;
    auto track = [&](jstring value) {
        if (value) localRefs.push_back(value);
        return value;
    };
    jstring jMethod = track(utf8ToJString(env, method));
    jstring jArgs = track(utf8ToJString(env, argsJson));

    jstring result = nullptr;
    try {
        result = static_cast<jstring>(
            env->CallObjectMethod(bridge->capability, bridge->callMethod, jMethod, jArgs));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            result = nullptr;
        }
    } catch (const std::exception&) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        result = nullptr;
    }

    std::string payload = "{\"ok\":false,\"error\":\"宿主能力调用失败\"}";
    if (result) {
        const jchar* chars = env->GetStringChars(result, nullptr);
        if (chars) {
            payload = utf16ToUtf8(chars, env->GetStringLength(result));
            env->ReleaseStringChars(result, chars);
        }
        env->DeleteLocalRef(result);
    }
    for (jstring ref : localRefs) env->DeleteLocalRef(ref);

    JSValue parsed = JS_ParseJSON(ctx, payload.c_str(), payload.size(), "<pjm>");
    if (JS_IsException(parsed)) {
        JS_FreeValue(ctx, JS_GetException(ctx));
        return JS_NewStringLen(ctx, payload.c_str(), payload.size());
    }
    return parsed;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_dhhxfggg_pjm_domain_sandbox_QuickJsEngine_nativeCreateBridge(
        JNIEnv* env,
        jclass,
        jobject bridge,
        jobject capability) {
    if (!env || (!bridge && !capability)) return 0;
    auto* host = new HostBridge();
    env->GetJavaVM(&host->vm);

    if (bridge) {
        host->bridge = env->NewGlobalRef(bridge);
        jclass cls = env->GetObjectClass(bridge);
        // Kotlin 签名：fun request(url: String, method: String, headersJson: String, body: String?): String
        host->requestMethod = env->GetMethodID(
            cls,
            "request",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"
        );
        env->DeleteLocalRef(cls);
        if (!host->requestMethod) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            env->DeleteGlobalRef(host->bridge);
            delete host;
            return 0;
        }
    }
    if (capability) {
        host->capability = env->NewGlobalRef(capability);
        jclass capCls = env->GetObjectClass(capability);
        // Kotlin 签名：fun call(method: String, argsJson: String): String
        host->callMethod = env->GetMethodID(
            capCls,
            "call",
            "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"
        );
        env->DeleteLocalRef(capCls);
        if (!host->callMethod) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            if (host->bridge) env->DeleteGlobalRef(host->bridge);
            env->DeleteGlobalRef(host->capability);
            delete host;
            return 0;
        }
    }
    return reinterpret_cast<jlong>(host);
}

extern "C" JNIEXPORT void JNICALL
Java_com_dhhxfggg_pjm_domain_sandbox_QuickJsEngine_nativeDestroyBridge(
        JNIEnv* env,
        jclass,
        jlong handle) {
    auto* host = reinterpret_cast<HostBridge*>(handle);
    if (!host) return;
    if (env) {
        if (host->bridge) env->DeleteGlobalRef(host->bridge);
        if (host->capability) env->DeleteGlobalRef(host->capability);
    }
    delete host;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dhhxfggg_pjm_domain_sandbox_QuickJsEngine_nativeEvaluate(
        JNIEnv* env,
        jclass,
        jstring jsource,
        jint timeoutMs,
        jint memoryLimitMb,
        jlong bridgeHandle) {
    if (!env || !jsource) {
        return env ? utf8ToJString(env, "{\"ok\":false,\"kind\":\"error\",\"error\":\"missing source\"}") : nullptr;
    }

    const jchar* chars = env->GetStringChars(jsource, nullptr);
    if (!chars) return nullptr;
    const std::string source = utf16ToUtf8(chars, env->GetStringLength(jsource));
    env->ReleaseStringChars(jsource, chars);

    const int32_t safeTimeout = timeoutMs > 0 && timeoutMs <= 60000 ? timeoutMs : 5000;
    const int32_t safeMemoryMb = memoryLimitMb > 0 && memoryLimitMb <= 128 ? memoryLimitMb : 8;

    EvalLimits limits;
    const auto now = std::chrono::steady_clock::now().time_since_epoch();
    limits.deadlineNs =
        std::chrono::duration_cast<std::chrono::nanoseconds>(now).count() +
        static_cast<int64_t>(safeTimeout) * 1000000LL;

    JSRuntime* runtime = JS_NewRuntime();
    if (!runtime) {
        return utf8ToJString(env, "{\"ok\":false,\"kind\":\"oom\",\"error\":\"runtime\"}");
    }

    JS_SetMemoryLimit(runtime, static_cast<size_t>(safeMemoryMb) * 1024 * 1024);
    JS_SetMaxStackSize(runtime, 256 * 1024);
    JS_SetInterruptHandler(runtime, interruptCallback, &limits);

    // 按需装配 intrinsic：不装 Promise/TypedArrays/BigFloat/BigDecimal —— 缩小攻击面。
    JSContext* context = JS_NewContextRaw(runtime);
    if (!context) {
        JS_FreeRuntime(runtime);
        return utf8ToJString(env, "{\"ok\":false,\"kind\":\"oom\",\"error\":\"context\"}");
    }
    JS_AddIntrinsicBaseObjects(context);
    // BaseObjects 会装上 JS 层的 eval / Function（它们都能执行任意代码）。
    // C API 的 JS_Eval 又依赖 eval_internal 被赋值，所以先装上内部实现，
    // 再把脚本能看见的这两个全局删掉 —— 内部能用，脚本够不着。
    JS_AddIntrinsicEval(context);
    JSValue global = JS_GetGlobalObject(context);
    JS_SetPropertyStr(context, global, "eval", JS_UNDEFINED);
    // Function 是第二条逃逸路径：(function(){}).constructor("...")() 等价 eval。
    // 仅删全局名不够：函数实例从 Function.prototype 继承 constructor，
    // 所以同时摘掉原型上的 constructor，并在 native 层把动态编译入口本身改为抛错。
    JS_SetPropertyStr(context, global, "Function", JS_UNDEFINED);
    JS_FreeValue(context, global);
    JS_AddIntrinsicStringNormalize(context);
    JS_AddIntrinsicRegExpCompiler(context);
    JS_AddIntrinsicRegExp(context);
    JS_AddIntrinsicJSON(context);
    JS_AddIntrinsicMapSet(context);

    // 所有 intrinsic 装配完毕后再清理原型上的 constructor：
    // 普通函数、生成器、异步函数、异步生成器各自有独立的函数原型对象（GeneratorFunction.prototype 等），
    // 单改 Function.prototype 盖不住它们。这里把它们的 constructor 锁死为不可写、不可配置的 undefined
    //（同时保留自有属性，避免原型链回落到 Object.prototype.constructor）。
    // native 侧 js_function_constructor 另有第一道硬拦截（恒抛 TypeError）。
    {
        const char* purgeCtor =
            "(function(){"
            "  var protos = [Object.getPrototypeOf(function(){})];"
            "  try { protos.push(Object.getPrototypeOf(function*(){})); } catch (e) {}"
            "  for (var i = 0; i < protos.length; i++) {"
            "    var p = protos[i];"
            "    if (p) Object.defineProperty(p, 'constructor', { value: undefined, writable: false, configurable: false });"
            "  }"
            "})();";
        JSValue purgeResult = JS_Eval(context, purgeCtor, strlen(purgeCtor), "<sandbox-init>", JS_EVAL_TYPE_GLOBAL | JS_EVAL_FLAG_STRICT);
        if (JS_IsException(purgeResult)) {
            JSValue exc = JS_GetException(context);
            size_t excLen = 0;
            const char* excText = JS_ToCStringLen(context, &excLen, exc);
            std::string escaped = excText ? jsonEscape(excText, excLen, 256) : std::string("sandbox init failed");
            if (excText) JS_FreeCString(context, excText);
            JS_FreeValue(context, exc);
            JS_FreeValue(context, purgeResult);
            JS_FreeContext(context);
            JS_FreeRuntime(runtime);
            return utf8ToJString(env, "{\"ok\":false,\"kind\":\"error\",\"error\":\"" + escaped + "\"}");
        }
        JS_FreeValue(context, purgeResult);
    }

    // 宿主 HTTP 出口：只有调用方显式传入 bridge 时才装。
    // 不传 = 纯计算沙箱，脚本里连 http 这个名字都不存在 ——
    // 「有没有网络」是构造期决定的事实，不是运行期的一个开关。
    auto* hostBridge = reinterpret_cast<HostBridge*>(bridgeHandle);
    if (hostBridge) {
        JS_SetContextOpaque(context, hostBridge);
        if (hostBridge->requestMethod) {
            JSValue httpObj = JS_NewObject(context);
            JS_SetPropertyStr(
                context,
                httpObj,
                "request",
                JS_NewCFunction(context, jsHttpRequest, "request", 2)
            );
            JSValue globalForHttp = JS_GetGlobalObject(context);
            JS_SetPropertyStr(context, globalForHttp, "http", httpObj);
            JS_FreeValue(context, globalForHttp);
        }
        if (hostBridge->callMethod) {
            JSValue pjmObj = JS_NewObject(context);
            JS_SetPropertyStr(
                context,
                pjmObj,
                "__call",
                JS_NewCFunction(context, jsPjmCall, "__call", 2)
            );
            JS_SetPropertyStr(context, pjmObj, "hostApiVersion", JS_NewInt32(context, 1));
            JSValue globalForPjm = JS_GetGlobalObject(context);
            JS_SetPropertyStr(context, globalForPjm, "pjm", pjmObj);
            JS_FreeValue(context, globalForPjm);
        }
    }

    std::string resultJson;
    JSValue value = JS_Eval(
        context,
        source.c_str(),
        source.size(),
        "<script>",
        JS_EVAL_TYPE_GLOBAL | JS_EVAL_FLAG_STRICT
    );

    if (JS_IsException(value)) {
        JSValue error = JS_GetException(context);
        size_t messageLen = 0;
        const char* message = JS_ToCStringLen(context, &messageLen, error);
        const std::string escaped =
            message ? jsonEscape(message, messageLen, MAX_OUTPUT_BYTES) : std::string("");
        if (message) JS_FreeCString(context, message);
        JS_FreeValue(context, error);
        const bool outOfMemory = !limits.interrupted && escaped.find("out of memory") != std::string::npos;
        const char* kind = limits.interrupted ? "timeout" : (outOfMemory ? "oom" : "error");
        resultJson = std::string("{\"ok\":false,\"kind\":\"") + kind +
                     "\",\"error\":\"" + escaped + "\"}";
    } else {
        size_t textLen = 0;
        const char* text = JS_ToCStringLen(context, &textLen, value);
        const std::string escaped =
            text ? jsonEscape(text, textLen, MAX_OUTPUT_BYTES) : std::string("undefined");
        if (text) JS_FreeCString(context, text);
        resultJson = "{\"ok\":true,\"kind\":\"ok\",\"value\":\"" + escaped + "\"}";
    }

    JS_FreeValue(context, value);
    JS_FreeContext(context);
    JS_FreeRuntime(runtime);

    return utf8ToJString(env, resultJson);
}
