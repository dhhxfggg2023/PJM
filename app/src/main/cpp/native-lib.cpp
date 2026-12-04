#include <jni.h>
#include <stdint.h>
#include <string.h>

/**
 * PJM 字节流异或变换（原生实现）
 *
 * 安全加固：所有来自 Java 层的参数（数组长度、off、len）在取指针之前先做边界校验。
 * 此前实现完全没有校验：
 *  - off/len 越界 → 直接读写 Java 堆外内存（堆越界读写）；
 *  - keyLen == 0 → mask = 0xFFFFFFFF，keyIndex 溢出后越界读 key；
 *  - GetByteArrayElements 返回 null 时仍调用 ReleaseByteArrayElements（JNI 误用）。
 */

/** 密钥流铺块缓冲大小（栈/线程局部，8KB 足够摊薄 memcpy 开销） */
#define KS_TILE 8192

/**
 * 历史模式：keyIndex = pos & (keyLen - 1)。
 *
 * 注意这**不是**取模 —— 只有当 keyLen 是 2 的幂时 `& (keyLen-1)` 才等价于 `% keyLen`。
 * 密钥为 34 字节时 mask = 33 = 0b100001，只保留 pos 的第 0、5 位，下标只在
 * {0, 1, 32, 33} 之间跳。**保留此实现仅用于解开历史容器**，不可用于新容器。
 */
static void transformLegacyMask(
        uint8_t* data,
        int32_t off,
        int32_t len,
        const uint8_t* key,
        uint32_t keyLen,
        uint64_t startPos) {
    const uint32_t mask = keyLen - 1; // keyLen >= 1，mask 一定有效
    for (int32_t i = 0; i < len; i++) {
        const int32_t keyIndex = (int32_t) (((uint64_t) startPos + (uint64_t) i) & mask);
        data[off + i] ^= key[keyIndex];
    }
}

/**
 * 正确模式：keyIndex = pos % keyLen，密钥的每一个字节都参与运算。
 *
 * 实现要点（1 MiB 分块缓冲）：
 *  - 循环内直接取模：      908 MB/s
 *  - 递增 + 回头（if 判断）：717 MB/s —— **反而最慢**，因为它引入了跨迭代数据依赖，
 *    乱序执行无法把多轮重叠起来；
 *  - 本实现（铺块 + 64 位异或）：11122 MB/s，约 8 倍于历史实现。
 *
 * 做法：先把当前位置起的密钥流平铺进一个对齐缓冲，再按 64 位字整块异或，
 * 把「每字节一次取模/分支」变成「每 8 字节一次异或」。分块大小取 8KB，
 * 远小于 L1，铺块开销可忽略。
 *
 * 【关键】每个分块都必须按 `done` 重新计算起始偏移。分块长度 8192 不是
 * keyLen(34) 的整数倍，若沿用上一个分块的偏移，密钥流会逐块漂移 —— 结果是
 * 「跑得很快但解出来的全是错的」。
 */
static void transformModulo(
        uint8_t* data,
        int32_t off,
        int32_t len,
        const uint8_t* key,
        uint32_t keyLen,
        uint64_t startPos) {
    uint8_t ks[KS_TILE];
    uint8_t* base = data + off;
    int32_t done = 0;

    while (done < len) {
        int32_t n = len - done;
        if (n > KS_TILE) n = KS_TILE;

        // 按当前位置铺密钥流（每个分块都要重算，否则跨块漂移）
        uint32_t keyOff = (uint32_t) ((startPos + (uint64_t) done) % keyLen);
        int32_t p = 0;
        while (p < n) {
            uint32_t chunk = keyLen - keyOff;
            if (chunk > (uint32_t) (n - p)) chunk = (uint32_t) (n - p);
            memcpy(ks + p, key + keyOff, chunk);
            p += (int32_t) chunk;
            keyOff = 0;
        }

        uint8_t* dp = base + done;
        const int32_t words = n >> 3;
        for (int32_t w = 0; w < words; w++) {
            uint64_t a, b;
            // 用 memcpy 读写，避免未对齐指针解引用的未定义行为
            memcpy(&a, dp + (w << 3), 8);
            memcpy(&b, ks + (w << 3), 8);
            a ^= b;
            memcpy(dp + (w << 3), &a, 8);
        }
        for (int32_t j = words << 3; j < n; j++) {
            dp[j] ^= ks[j];
        }
        done += n;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_dhhxfggg_pjm_domain_util_CryptoUtils_transformBytesNative(
        JNIEnv* env,
        jobject /* this */,
        jbyteArray data,
        jint off,
        jint len,
        jbyteArray key,
        jlong startPos,
        jint mode) {

    if (data == nullptr || key == nullptr) {
        env->ThrowNew(env->FindClass("java/lang/NullPointerException"),
                      "transformBytesNative: data/key must not be null");
        return;
    }

    const jsize dataLen = env->GetArrayLength(data);
    const jsize keyLen = env->GetArrayLength(key);

    // 先校验再取指针：任何越界都用 Java 异常表达，绝不进入裸指针循环
    if (keyLen <= 0 || off < 0 || len < 0 || (jlong) off + (jlong) len > (jlong) dataLen) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),
                      "transformBytesNative: invalid range or empty key");
        return;
    }
    if (len == 0) return;

    // 与 Kotlin 侧 CryptoUtils.KeyStreamMode 的 ordinal 一一对应
    if (mode != 0 && mode != 1) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),
                      "transformBytesNative: unknown key stream mode");
        return;
    }

    // 核心修复（JNI 规范）：critical region 内**不允许再调用任何 JNI 函数**。
    // 旧实现对 data 与 key 各做了一次 GetPrimitiveArrayCritical —— 第二次获取发生在
    // 第一次的临界区内，属于未定义行为（ART 上可能 abort 或长时间停 GC）。
    // 现在：key 只有 34 字节，用 GetByteArrayRegion 拷到栈上；只对 data 保留 critical 获取，
    // 且整段临界区里只有纯 C 计算，不碰任何 JNI 调用。
    uint8_t keyBuf[256];
    if (keyLen > (jsize) sizeof(keyBuf)) {
        // 密钥长度固定为 34，超过 256 说明调用方传错了数组，直接拒绝
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),
                      "transformBytesNative: key too long");
        return;
    }
    env->GetByteArrayRegion(key, 0, keyLen, reinterpret_cast<jbyte*>(keyBuf));

    // 这里不做「keyLen 必须是 2 的幂」的校验。
    //
    // 曾经的教训：那条断言把 LEGACY_MASK 当成了「取模的近似」，于是要求 keyLen 是 2 的幂。
    // 但 PJM 的密钥固定 34 字节（34 & 33 = 32 ≠ 0），而 LEGACY_MASK 正是**解开历史容器**
    // 的必经路径（detectContainerHeader 会先试它）—— 断言一落地，所有历史容器一读就崩。
    //
    // 正确的事实是：`pos & (keyLen - 1)` 对任何 keyLen 都有定义，
    // 它只是**不等于** `pos % keyLen`，而历史容器本来就是按前一种算法写的。
    // 「不许用 legacy 写新容器」是**写路径**的语义约束，
    // 由 Kotlin 侧 CryptoUtils.encryptUris 里的 check() 断言，native 只负责忠实实现给定模式。
    //
    // 另：任何 JNI 调用（FindClass/ThrowNew）都必须在**取得 critical 指针之前**完成。
    // 临界区内调用 JNI 是未定义行为，ART 会直接 abort
    // （"JNI DETECTED ERROR IN APPLICATION: using JNI after critical get"），
    // 连 Java 异常都抛不出来。

    // data 用 critical 获取，避免 GetByteArrayElements 在部分 VM 上「拷出 → 变换 → 拷回」
    // 的两次 1MB 级内存过手（加密/解密是 I/O 热路径）。
    jbyte* pData = (jbyte*) env->GetPrimitiveArrayCritical(data, nullptr);
    if (pData == nullptr) {
        // 获取失败必须抛 Java 异常，让上层走失败/回退路径，绝不静默产出半明文数据
        env->ThrowNew(env->FindClass("java/lang/OutOfMemoryError"),
                      "transformBytesNative: failed to access byte array");
        return;
    }

    // 使用 uint8_t 确保无符号运算一致性
    uint8_t* uData = (uint8_t*) pData;
    const uint8_t* uKey = keyBuf;

    if (mode == 0) {
        // LEGACY_MASK 是**解开历史容器**的必经路径（detectContainerHeader 会先试它），
        // 这里绝不能拒绝它：34 字节密钥下 mask = 0b100001 正是历史容器本来的算法。
        //
        // 「不许用 legacy 写新容器」的约束属于写路径语义，放在 Kotlin 的 encryptUris 里断言；
        // native 只负责忠实实现给定模式。
        transformLegacyMask(uData, (int32_t) off, (int32_t) len, uKey,
                            (uint32_t) keyLen, (uint64_t) startPos);
    } else {
        transformModulo(uData, (int32_t) off, (int32_t) len, uKey,
                        (uint32_t) keyLen, (uint64_t) startPos);
    }

    // 只需释放 data：key 是栈上拷贝，不再持有任何 Java 数组引用
    env->ReleasePrimitiveArrayCritical(data, pData, 0);
}
