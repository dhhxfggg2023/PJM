package com.dhhxfggg.pjm.domain.shizuku

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * PJM 内置特权服务入口（app_process 启动）。
 *
 * 通过 adb 以 shell (UID 2000) 身份运行：
 *   adb shell sh /sdcard/Android/data/com.dhhxfggg.pjm/files/start.sh
 *   （脚本按自身位置推导 IO 目录，不依赖执行者的当前用户；但 adb 固定以 user 0
 *     运行，工作资料 / 多用户下读不到本用户存储（Permission denied），
 *     那种场景只能用 Shizuku 启动。）
 *
 * 通信方式：文件队列（而非 TCP socket —— Android 14 SELinux 禁止
 * untrusted_app 连接 shell 域监听的 TCP 端口）。
 * - app 写请求文件 req_<seq>.txt 到共享目录
 * - server 轮询处理，写响应文件 resp_<seq>.txt
 * - 共享目录：/sdcard/Android/data/<pkg>/files/io/（app 与 shell 均可读写）
 *
 * 目录访问边界（澄清一个常见的误判）：本目录位于 `Android/data/<pkg>/` 之下，
 * 自 Android 4.4（API 19）起该路径就是**应用专属**的 —— 其它应用即使持有
 * WRITE_EXTERNAL_STORAGE 也无法在其中创建/覆盖文件。而本项目 minSdk = 24，
 * 因此「其它应用伪造请求文件/替换 start.sh」这一攻击路径在受支持的版本上并不成立；
 * 固定 token 的实际作用是防止**误触发**，不是防伪。下面仍然做了参数校验与
 * 「只删自己的文件」，作为纵深防御与防手滑。
 *
 * 注意：本类仅依赖 java.*，不依赖 Android Context（shell 进程不可用）。
 */
object FileServerMain {
    /** 共享 IO 目录（相对外部 files 目录） */
    const val IO_DIR_NAME = "io"

    /** 简单鉴权令牌 */
    private const val AUTH_TOKEN = "pjm_privileged_v1"

    /** 请求/响应文件名前缀 */
    private const val REQ_PREFIX = "req_"
    private const val RESP_PREFIX = "resp_"

    /** 客户端写请求用的临时文件前缀（与 EmbeddedPrivilegedIo.TMP_PREFIX 保持一致） */
    private const val TMP_PREFIX = "tmp_"

    /** 轮询间隔（毫秒） */
    private const val POLL_INTERVAL = 100L

    /**
     * `walk` 单次响应允许返回的最大文件数。
     *
     * 超过就返回 `ERR` 而不是**静默截断** —— 截断会让调用方拿到一份"看起来完整、
     * 实际缺文件"的列表，那种错误比慢得多更糟。调用方收到 ERR 会退回逐目录遍历。
     */
    private const val WALK_MAX_ENTRIES = PrivilegedProtocol.WALK_MAX_ENTRIES

    /**
     * 单目录 list 的条目上限。
     *
     * walk 通道返回的是整棵树的文件清单（有 20000 条上限），而 list 只列一层目录；
     * 一层目录超过这个数量几乎是「下载缓存根目录」这种极端情况，此时应改走 walk。
     * 重点是**不要**把几万行拼成一条响应：那会直接撑爆 Binder 事务。
     */
    internal const val LIST_MAX_ENTRIES = PrivilegedProtocol.LIST_MAX_ENTRIES

    @JvmStatic
    fun main(args: Array<String>) {
        val ioDir = File(args.firstOrNull() ?: "")
        if (ioDir.path.isEmpty()) {
            println("PJM privileged server: usage: FileServerMain <io_dir>")
            return
        }
        // 校验传入目录。
        // 下面会清理该目录，若参数写错（例如误传 /sdcard 或 /data/local/tmp），
        // 就会把这个 shell 可写目录里的文件全部删掉。这里要求路径必须是
        // 本应用的共享 IO 目录 `<外部私有目录>/files/io`，与 EmbeddedPrivilegedIo
        // 的实际用法（以及 start.sh 传参）完全一致，不影响正常启动。
        val normalized = ioDir.absolutePath.replace('\\', '/').trimEnd('/')
        if (!normalized.endsWith("/files/$IO_DIR_NAME")) {
            println("PJM privileged server: 拒绝启动 —— ioDir 必须是 <外部私有目录>/files/$IO_DIR_NAME")
            System.out.flush()
            return
        }
        println("PJM privileged server starting (uid=${android.os.Process.myUid()})")
        System.out.flush()
        if (!ioDir.exists()) ioDir.mkdirs()

        // 启动时清理残留请求/响应/临时文件。
        // 只删本协议自己的文件，不能用 `listFiles()?.forEach { it.delete() }`：
        // 那会把该目录下的**所有**文件删光 —— 一旦传错目录就是一次数据破坏。
        ioDir
            .listFiles { f ->
                f.isFile &&
                    (
                        f.name.startsWith(REQ_PREFIX) ||
                            f.name.startsWith(RESP_PREFIX) ||
                            f.name.startsWith(TMP_PREFIX)
                    )
            }?.forEach { it.delete() }

        // 请求去重：保证同一个请求只会被处理一次（见 RequestDispatcher 说明）
        val dispatcher = RequestDispatcher()
        val workerPool =
            java.util.concurrent.Executors
                .newFixedThreadPool(4)

        while (true) {
            try {
                val reqFiles =
                    ioDir
                        .listFiles { f -> f.isFile && isRequestFileName(f.name) }
                        ?.sortedBy { it.name }
                reqFiles?.forEach { reqFile ->
                    // 去重：已在处理中的请求直接跳过。
                    // 大文件复制耗时超过一个轮询周期时，会为同一个请求再起一个线程，
                    // 两个线程同时写同一目标文件 → 文件被截断为 0 → 客户端报「复制失败」。
                    // 详见 [RequestDispatcher]。
                    if (!dispatcher.tryAcquire(reqFile.name)) return@forEach
                    // 每请求一个线程处理（并发），
                    // 避免删除大目录（10G+）的 deleteRecursively 阻塞整个服务，导致其他命令全部超时。
                    // 固定线程池：一个请求一个 Thread 的话，请求一多就是几百个线程
                    workerPool.execute {
                        try {
                            handleRequest(reqFile, ioDir)
                        } catch (e: Exception) {
                            println("PJM privileged server: handle error: ${e.javaClass.simpleName}")
                            System.out.flush()
                        } finally {
                            // 顺序要紧：先删请求文件，再释放认领。
                            // 反过来的话，删除与释放之间的一轮轮询会重新认领同一个请求。
                            reqFile.delete()
                            dispatcher.release(reqFile.name)
                        }
                    }
                }
            } catch (e: Exception) {
                println("PJM privileged server: poll error: ${e.javaClass.simpleName}")
            }
            try {
                Thread.sleep(POLL_INTERVAL)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    /**
     * 递归遍历目录树，返回（每项形如 `F<NUL>绝对路径<NUL>字节数`）以及是否因超限被截断。
     *
     * 抽成独立函数是为了可测：这段逻辑跑在 shell 进程里，真机上很难触发边界情况。
     *
     * ## 为什么字段分隔符用 NUL 而不是 `|`
     * `|` 是**合法文件名字符**。用 `|` 分隔时，路径里一旦出现 `|` 就会被切错，
     * 而且不会报错 —— 只会静默给出错误的路径和 0 大小。NUL（U+0000）是 POSIX
     * 文件名中**唯一保证不可能出现**的字节，因此不会与内容冲突。
     * 项与项之间用换行分隔。
     *
     * 用显式栈而非递归 —— B 站缓存目录层级深、目录多，递归有爆栈风险。
     *
     * @return `first` 为条目列表；`second` 为 true 表示达到 [WALK_MAX_ENTRIES] 被截断，
     *   调用方此时**必须**报错而不是使用这份不完整的列表。
     */
    internal fun walkTree(
        root: File,
        maxDepth: Int,
    ): Pair<List<String>, Boolean> {
        val out = ArrayList<String>(1024)
        val stack = ArrayDeque<Pair<File, Int>>()
        stack.addLast(root to 0)
        while (stack.isNotEmpty()) {
            val (dir, depth) = stack.removeLast()
            if (depth > maxDepth) continue
            val children = dir.listFiles() ?: continue
            for (c in children) {
                try {
                    if (c.isDirectory) {
                        stack.addLast(c to depth + 1)
                    } else {
                        if (out.size >= WALK_MAX_ENTRIES) return out to true
                        out.add(PrivilegedProtocol.encodeWalkEntry(c.absolutePath, c.length()))
                    }
                } catch (_: Exception) {
                    // 单个条目读不到（权限/竞态）不应中断整棵树
                }
            }
        }
        return out to false
    }

    /**
     * 请求分发器：保证**同一个请求只会被处理一次**。
     *
     * ## 为什么必须有它
     * 主循环每 100ms 重新列出请求目录，只靠「处理完就删掉请求文件」去重是不够的：
     * **大文件复制要花很久**，处理线程删掉文件之前，下一轮会再次看到同一个请求，
     * 于是**又起一个线程处理它**。两个线程同时写同一个目标文件：
     *
     *  - 第二次 `outputStream()` 会把目标文件**截断为 0**；
     *  - 先完成的线程执行 `destFile.length()`，于是响应变成 `OK\t0`；
     *  - 客户端判定「复制了 0 字节」→ 当作失败 → 报
     *    「复制视频流失败（特权服务未就绪或超时）」→ **视频永远无法导入**。
     *
     * 文件越大复制越久、被重复处理的窗口越大，所以 4K / 1080P60 这类
     * 大码率视频最容易失败。
     *
     * 更危险的是：两个线程交错写入，最终长度可能**看起来正确**，
     * 但内容已经损坏 —— 那会产出「导入成功却打不开」的坏文件。
     *
     * 抽成独立类是为了可测：并发时序在真机上极难稳定复现。
     */
    internal class RequestDispatcher {
        private val inFlight = ConcurrentHashMap.newKeySet<String>()

        /**
         * 尝试认领一个请求。返回 false 表示**已在处理中**，本次必须跳过。
         * 原子操作（基于 Set.add），因此并发轮询下也只会有一个成功。
         */
        fun tryAcquire(name: String): Boolean = inFlight.add(name)

        /** 处理结束（请求文件已删除后）调用，允许该名字将来被重新认领。 */
        fun release(name: String) {
            inFlight.remove(name)
        }

        /** 当前在处理的请求数（诊断用） */
        val inFlightCount: Int get() = inFlight.size
    }

    /**
     * 判断文件名是否是一个**待处理的请求**。
     *
     * ## 为什么必须同时要求 `.txt` 结尾
     * 客户端写请求是「先写临时文件、再 rename」以保证原子性，临时文件叫
     * `req_<seq>.tmp`。只判断 `startsWith(REQ_PREFIX)` 会出这些问题：
     *
     *  1. 服务端把**尚未写完的临时文件**当成请求处理了；
     *  2. 处理完照例删除请求文件 —— 把客户端的临时文件删掉了；
     *  3. 客户端的 `renameTo` 因此失败，退回非原子写入；
     *  4. 而服务端早已把响应写到了 `resp_<seq>.tmp.txt`（**没有任何人读这个文件**）；
     *  5. 客户端等满 15 秒超时 → 文件操作**静默失败**。
     *
     * 只认 `.txt` 结尾即可根除：临时文件永远匹配不上，恰好写完的请求才被处理。
     */
    internal fun isRequestFileName(name: String): Boolean = name.startsWith(REQ_PREFIX) && name.endsWith(".txt")

    private fun handleRequest(
        reqFile: File,
        ioDir: File,
    ) {
        val lines = reqFile.readLines()
        val seq = reqFile.name.removePrefix(REQ_PREFIX).removeSuffix(".txt")
        println("PJM server got req: ${reqFile.name}, lines=${lines.size}")
        System.out.flush()
        // 第一行鉴权。
        // 失败时必须写回响应文件：客户端在等 resp_<seq>.txt，服务端直接 return 的话
        // 它要白等满一次超时（15s/60s），表现为「文件操作莫名卡住然后失败」，日志里还看不到原因。
        // 同时不要把 token 原文打进日志：它存放在应用外部目录，日志又常被导出分享。
        if (lines.firstOrNull() != AUTH_TOKEN) {
            println("PJM server: auth failed (token mismatch) for ${reqFile.name}")
            System.out.flush()
            writeResponse(ioDir, seq, "ERR\tunauthorized")
            return
        }
        // 协议固定两行：第 0 行 token、第 1 行命令。多出行（如路径夹带换行）直接拒绝。
        if (lines.size != 2) {
            writeResponse(ioDir, seq, "ERR\tinvalid request")
            return
        }
        val parts = PrivilegedProtocol.decodeCommandLine(lines[1])
        if (parts == null) {
            writeResponse(ioDir, seq, "ERR\tinvalid arguments")
            return
        }
        val cmd = parts[0]
        // 核心加固（特权边界）：服务以 shell 身份运行，命令里的绝对路径必须限制在
        // 共享存储内；copy 的落地目录只允许应用自己的 external-files 目录。
        // 这样即使旧系统（API 24–29）有应用能往请求目录写文件，也无法借 shell 读写
        // /data、/system 或把文件写到任意位置。
        val externalRoot = ioDir.parentFile?.parentFile ?: ioDir

        val resp =
            try {
                when (cmd) {
                    "list" -> {
                        val path = parts.getOrNull(1) ?: ""
                        val dir = File(path)
                        if (!isSharedStoragePath(path)) {
                            "ERR\tpath not allowed"
                        } else if (!dir.exists() || !dir.isDirectory) {
                            "OK\t"
                        } else {
                            // 字段用 NUL 分隔，不用 `|`：`|` 是合法文件名字符，
                            // 名字里出现它时按 `|` 切分会静默截断路径、把大小读成 0，
                            // 且不报任何错。NUL 是 POSIX 文件名里唯一不可能出现的字节。
                            // 与 walk 通道 / AIDL 通道（FileBridgeService）保持同一套编码。
                            val children = dir.listFiles()
                            if (children != null && children.size > LIST_MAX_ENTRIES) {
                                // 不设上限时，一个几万条目的目录会被拼成一个巨大的单行响应，
                                // 一次 IPC 就超过 Binder 的 1MB 事务上限，结果是 TransactionTooLarge
                                // 被系统杀掉或静默截断。目录分页由调用方负责（walk 通道仍可整棵树一次取）。
                                "ERR\tlist too large (>$LIST_MAX_ENTRIES)"
                            } else {
                                val items =
                                    children
                                        ?.mapNotNull { f ->
                                            try {
                                                PrivilegedProtocol.encodeListEntry(f.isDirectory, f.name, f.length())
                                            } catch (_: Exception) {
                                                null
                                            }
                                        }?.joinToString("\n") ?: ""
                                "OK\t$items"
                            }
                        }
                    }
                    "copy" -> {
                        val src = parts.getOrNull(1) ?: ""
                        val dest = parts.getOrNull(2) ?: ""
                        val srcFile = File(src)
                        if (!isSharedStoragePath(src)) {
                            "ERR\tsource not allowed"
                        } else if (!isAllowedCopyDestination(dest, externalRoot)) {
                            // 只做字符串判定挡不住符号链接：外部私有目录里预置一个指向 /data/... 的链接，
                            // shell 身份写 dest 就会越界覆写白名单外的文件。与 AIDL 通道同一不变量：
                            // 打开前用 canonicalPath 复检真实落点仍在应用 external-files 根内。
                            "ERR\tdestination not allowed"
                        } else if (!srcFile.exists() || !srcFile.isFile) {
                            "ERR\tsource not found"
                        } else {
                            val destFile = File(dest)
                            destFile.parentFile?.mkdirs()
                            srcFile.inputStream().use { input ->
                                destFile.outputStream().use { output ->
                                    input.copyTo(output, 1 shl 20)
                                    output.flush()
                                    output.fd.sync()
                                }
                            }
                            "OK\t${destFile.length()}"
                        }
                    }
                    "delete" -> {
                        val path = parts.getOrNull(1) ?: ""
                        val f = File(path)
                        // 与 AIDL 侧统一，禁止删除共享存储根与一级子目录（DCIM/Download 等）。
                        // 跟随软链后再判一次：链接目标可能是共享存储外，或是一级目录。
                        if (!PrivilegedPaths.isSafeDeleteTargetFollowingLinks(path)) {
                            "ERR\tpath not allowed"
                        } else if (!f.exists()) {
                            "OK\ttrue"
                        } else {
                            val ok = if (f.isDirectory) f.deleteRecursively() else f.delete()
                            "OK\t$ok"
                        }
                    }
                    "exists" -> {
                        val path = parts.getOrNull(1) ?: ""
                        if (!isSharedStoragePath(path)) "ERR\tpath not allowed" else "OK\t${File(path).exists()}"
                    }
                    "read" -> {
                        val path = parts.getOrNull(1) ?: ""
                        val f = File(path)
                        if (!isSharedStoragePath(path)) {
                            "ERR\tpath not allowed"
                        } else if (f.exists() && f.isFile && f.length() < 4L * 1024 * 1024) {
                            "OK\t${f.readText(Charsets.UTF_8)}"
                        } else {
                            "ERR\tread failed"
                        }
                    }
                    "walk" -> {
                        val rootPath = parts[1]
                        val maxDepth = parts.getOrNull(2)?.toIntOrNull() ?: 8
                        val root = File(rootPath)
                        if (!isSharedStoragePath(rootPath)) {
                            "ERR\tpath not allowed"
                        } else if (!root.exists() || !root.isDirectory) {
                            "OK\t"
                        } else {
                            val (items, truncated) = walkTree(root, maxDepth)
                            if (truncated) {
                                "ERR\twalk too large (>$WALK_MAX_ENTRIES)"
                            } else {
                                "OK\t${items.joinToString("\n")}"
                            }
                        }
                    }
                    "ping" -> "OK\tpong"
                    else -> "ERR\tunknown cmd: $cmd"
                }
            } catch (e: Exception) {
                "ERR\toperation failed"
            }

        writeResponse(ioDir, seq, resp)
    }

    private fun writeResponse(
        ioDir: File,
        seq: String,
        resp: String,
    ) {
        // 写响应文件（原子：先 .tmp 再 rename）
        val respFile = File(ioDir, "${RESP_PREFIX}$seq.txt")
        val tmpFile = File(ioDir, "${RESP_PREFIX}$seq.tmp")
        tmpFile.writeText(resp + "\n")
        if (tmpFile.renameTo(respFile)) {
            tmpFile.delete()
        } else {
            respFile.writeText(resp + "\n")
        }
    }

    /**
     * 共享存储白名单。
     *
     * 必须**跟随符号链接**再判一次：服务以 shell(UID 2000) 身份运行，
     * 在共享存储里放一个指向 `/data/...` 的软链，纯字符串白名单会放行，
     * read/walk/copy 就能读到边界之外。AIDL 通道（FileBridgeService）
     * 一直用 `canonicalPath` 复检，两个通道必须同一条不变量。
     */
    private fun isSharedStoragePath(path: String): Boolean = PrivilegedPaths.isSharedStorageFollowingLinks(path)

    /** 是否位于指定目录内（用于限制 copy 的落地目录）。 */
    private fun isInsidePath(
        path: String,
        root: File,
    ): Boolean = PrivilegedPaths.isInside(path, root)

    /**
     * copy 落点校验：字符串白名单 + 解析符号链接后的真实路径复检。
     *
     * 目录尚不存在时 canonicalPath 仍会把已存在的父目录链接展开，再拼上剩余段，
     * 所以预置的链接目录同样会被识别。解析失败一律拒绝。
     */
    private fun isAllowedCopyDestination(
        path: String,
        root: File,
    ): Boolean {
        if (!isInsidePath(path, root)) return false
        val rootReal = runCatching { root.canonicalPath }.getOrNull() ?: return false
        val destReal = runCatching { File(path).canonicalPath }.getOrNull() ?: return false
        return destReal.startsWith(rootReal + File.separator)
    }
}
