package com.dhhxfggg.pjm.domain.sandbox

/**
 * 一个「学会的能力」的声明。
 *
 * ### 为什么要有 manifest 而不是直接跑脚本
 * 脚本能做什么，必须在**安装时**就说清楚，因为那是用户唯一一次真正审视它的机会。
 * 运行期再问「要不要允许访问这个域名」已经晚了 —— 用户看不出后果，只会一路点是。
 * 所以 manifest 就是这份契约：主机白名单、凭据范围、入口函数，装的时候一次看清。
 *
 * ### 声明之外一律拒绝
 * 没声明的域名访问不了、没声明的凭据注入不了。这不是「默认允许 + 黑名单」，
 * 因为黑名单永远漏，而漏掉的恰好是还没被想到的那条路。
 */
data class SandboxPlugin(
    /** 稳定标识，重装同名插件视为升级 */
    val id: String,
    /** 给用户看的名字 */
    val name: String,
    /** 这个插件做什么；用户审批时读的就是这句话 */
    val description: String,
    /**
     * 允许访问的主机（精确匹配）。
     *
     * 不接受通配符：`*.example.com` 这类写法一旦支持，
     * 就等于允许插件访问该域下任意子域，而用户审批时看到的是一行字。
     */
    val allowHosts: List<String> = emptyList(),
    /** 允许注入凭据的主机；必须是 [allowHosts] 的子集 */
    val credentialHosts: List<String> = emptyList(),
    /** JS 源码；约定导出一个 run(input) 函数作为入口 */
    val script: String,
    /** 插件版本；重装同名插件时用于审批卡展示与权限 Diff */
    val version: String = "1.0.0",
    /** 声明的权限集合（见 PluginPermission），审批卡与动态工具推导共用 */
    val permissions: List<String> = listOf("net:http"),
    /** URL 匹配模式，命中后自动提示模型使用本插件 */
    val matchUrls: List<String> = emptyList(),
    /** 精简 JSON Schema；给模型工具调用时替代默认 input 参数 */
    val inputSchema: String? = null,
    /** 单次运行超时（毫秒），受 SandboxHttpPolicy.RUN_TIMEOUT_MS 上限约束 */
    val timeoutMs: Int = SandboxHttpPolicy.RUN_TIMEOUT_MS,
    /** 宿主能力总线最低版本；高于当前版本时拒绝运行 */
    val minHostApi: Int = 1,
) {
    /**
     * 自检：manifest 自身是否自洽。
     *
     * 返回问题列表而不是布尔值：安装失败时要告诉用户**哪一条**不对，
     * 否则用户只会看到一个「安装失败」，然后反复重试同一个包。
     */
    fun validate(): List<String> {
        val problems = mutableListOf<String>()
        if (id.isBlank()) problems += "缺少 id"
        if (name.isBlank()) problems += "缺少 name"
        if (script.isBlank()) problems += "缺少脚本"
        if (description.isBlank()) problems += "缺少说明：用户靠它判断要不要装"

        // id 是 AI 之后调用它时唯一要复述的东西，也是登记表的键。
        // 带空格/大写/标点的 id 会让「模型照着清单再念一遍」变成一个静默的失配。
        if (id.isNotBlank() && !ID_PATTERN.matches(id)) {
            problems += "id 只能用小写字母、数字、点、下划线与连字符（例如 net.example.bili），实际是 " + id
        }
        if (version.isBlank() || !VERSION_PATTERN.matches(version)) {
            problems += "version 格式不合法（示例 1.0.0）"
        }
        val unknownPermissions = permissions.filterNot { it in PluginPermission.ALL }
        if (unknownPermissions.isNotEmpty()) {
            problems += "permissions 含未知权限：" + unknownPermissions.joinToString("、")
        }
        if (minHostApi < 1 || minHostApi > HOST_API_VERSION) {
            problems += "minHostApi 超出支持范围（1..$HOST_API_VERSION）"
        }
        if (timeoutMs <= 0 || timeoutMs > MAX_TIMEOUT_MS) {
            problems += "timeoutMs 超出范围（1..$MAX_TIMEOUT_MS）"
        }
        if (inputSchema != null &&
            runCatching {
                kotlinx.serialization.json.Json
                    .parseToJsonElement(inputSchema.orEmpty())
            }.isFailure
        ) {
            problems += "input_schema 不是合法 JSON"
        }
        if (script.length > MAX_SCRIPT_CHARS) {
            problems += "脚本过长（" + script.length + " 字符，上限 " + MAX_SCRIPT_CHARS + "）"
        }

        val normalizedHosts = allowHosts.map { normalizeHostKey(it).orEmpty() }
        if (normalizedHosts.any { it.isEmpty() }) problems += "allow_hosts 里有空项"
        if (normalizedHosts.any { it.contains('*') }) {
            problems += "allow_hosts 不支持通配符，请逐个列出主机"
        }
        // 写成 URL 或带端口的条目**永远匹配不上**（匹配用的是 HttpUrl.host）。
        // 不在装之前拦下来的话，插件会安静地变成「不访问网络」，
        // 而用户在审批卡上以为自己批准了对那个站点的访问。
        normalizedHosts.filter { it.isNotEmpty() && !isHostShaped(it) }.forEach { host ->
            problems += "allow_hosts 里的 " + host + " 不是主机名：只写主机，不要带协议、路径或端口"
        }

        // 凭据范围必须被访问白名单包住：否则声明了却永远取不到，是误导
        val normalizedCreds = credentialHosts.map { normalizeHostKey(it).orEmpty() }
        normalizedCreds.filterNot { it in normalizedHosts }.forEach { host ->
            problems += "credential_hosts 里的 " + host + " 不在 allow_hosts 中"
        }
        return problems
    }

    fun normalizedAllowHosts(): Set<String> = allowHosts.mapNotNull { normalizeHostKey(it) }.toSet()

    fun normalizedCredentialHosts(): Set<String> = credentialHosts.mapNotNull { normalizeHostKey(it) }.toSet()

    companion object {
        /** 当前宿主能力总线版本 */
        const val HOST_API_VERSION = 1

        /** 插件可声明的最长运行时间（毫秒） */
        const val MAX_TIMEOUT_MS = 120_000

        private val VERSION_PATTERN = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+$")

        /** id 的字符集：小写、数字、点、下划线、连字符。别的地方按它做匹配与展示。 */
        private val ID_PATTERN = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")

        /**
         * manifest 文本上限。
         *
         * 这份文本由模型产出、原样进审批卡。没有上限时它会变成一个可以
         * 撑爆界面、也能把上下文预算吃光的入口 —— 而一份 honest 的 manifest
         * 本来就只有几 KB。
         */
        const val MAX_MANIFEST_CHARS = 64 * 1024

        /** 脚本上限。与 manifest 上限分开：脚本是其中最大的一块，值得单独一个说法。 */
        const val MAX_SCRIPT_CHARS = 48 * 1024

        /**
         * 主机名归一化统一委托给凭据槽的唯一实现，避免两份实现算出不同的键，
         * 导致清单里声明的主机与凭据槽对不上、凭据静默不注入。
         */
        private fun normalizeHostKey(raw: String): String? = SandboxCredentialStore.normalizeHostKey(raw)

        /**
         * 这一项像不像一个主机名。
         *
         * 只挡「显然不可能是主机」的形状：带协议、带路径、带端口、带空格。
         * 不追求把主机名语法校完 —— 真正的裁决在运行期由
         * [SandboxHttpPolicy] 用 OkHttp 解析出的 host 做精确匹配，
         * 这里的目的只是别让用户批准一份永远不可能命中的清单。
         */
        private fun isHostShaped(host: String): Boolean {
            if (host.contains('/') || host.contains(' ') || host.contains('@')) return false
            // IPv6 字面量必须带方括号；带端口的条目用 : 区分（IPv6 已经在上一条被放过）
            if (host.contains(':')) return host.startsWith("[") && host.endsWith("]")
            return host.isNotEmpty()
        }

        /**
         * 给 AI 看的插件编写规范。
         *
         * 放在这里而不是工具里，是为了让规范和 [validate] 共享同一个所有者：
         * 规则改了规范跟着改，不会出现「文档说可以、校验说不行」。
         * 人不用读它 —— 它会被 get_plugin_spec 原样交给模型。
         */
        val AI_SPEC: String =
            """
            插件是让 PJM 学会新能力的脚本。写好后用 install_plugin 提交 manifest，用户确认一次就装上了。
            字段：
            - id：稳定标识，字符串，非空，只能用 [a-z0-9._-]，最长 64 字符，且必须小写字母或数字开头。同名再次安装视为升级。用反向域名式命名，如 net.example.bili。
            - name：给用户看的名字，非空。
            - description：一句话说清这个插件做什么，非空。用户靠这句话决定是否安装，必须诚实。
            - allow_hosts：允许访问的主机数组，精确匹配，逐项列出，不支持通配符。只写主机名，不要带 https://、路径或端口。
            - credential_hosts：允许注入凭据的主机数组，必须是 allow_hosts 的子集；只列真正需要登录的域。
            - script：JS 源码字符串，必须定义 run(input) 函数，返回字符串。input 是 JSON 字符串参数。
            硬规则：
            1. 只写纯 JS。没有 eval、Function、require、fetch、文件系统、进程；不能使用 Promise。
            2. 网络只能走 http.request(url, opts)。opts 可含 method、headers、body；返回对象有 ok/status/body/url，失败时有 error。
            3. 访问 allow_hosts 之外的主机会被拒绝；没列进 credential_hosts 的主机不会带凭据。带凭据的请求只能走 HTTPS，重定向到明文 HTTP 会被拒绝。
            4. 请求头值写 <pjm-credential> 表示使用这个主机已保存的凭据（仅 HTTPS）。不要拼接、不要改写到别处；你看不到明文。
            5. 脚本在 ${SandboxHttpPolicy.RUN_TIMEOUT_MS / 1000} 秒内必须返回，内存上限 ${SandboxHttpPolicy.RUN_MEMORY_MB}MB，单响应 ${SandboxHttpPolicy.MAX_RESPONSE_BYTES / (1024L * 1024L)}MB、累计 ${SandboxHttpPolicy.MAX_TOTAL_BYTES / (1024L * 1024L)}MB、最多 ${SandboxHttpPolicy.MAX_REQUESTS} 次请求、${SandboxHttpPolicy.MAX_REDIRECTS} 跳重定向。
            6. 不要把凭据、Cookie、Token 写进返回值或日志。返回的只是给用户看的结果文本。
            完整示例（解析一个公开 JSON 接口）：
            {
              "id": "net.example.demo",
              "name": "示例解析器",
              "description": "读取公开接口并返回条目数",
              "allow_hosts": ["api.example.com"],
              "credential_hosts": [],
              "script": "function run(input) { var r = http.request('https://api.example.com/items'); if (!r.ok) return '失败:' + r.error; var d = JSON.parse(r.body); return '共 ' + d.items.length + ' 项'; }"
            }
            需要登录时，把主机同时写进 allow_hosts 与 credential_hosts，并在请求头里写Authorization: <pjm-credential>。
            宿主能力总线（M4）：脚本可用 pjm.utils/html/kv/cabinet/workspace/archive/media/doc/kb/ui/http 命名空间（如 pjm.cabinet.query({limit:20})、pjm.html.select(html, 'a')、pjm.kv.set('k','v')）。pjm.hostApiVersion === 1。每个能力都必须在 permissions 里声明所需权限，未声明的调用会被拒绝并返回 {ok:false,error}；capability 名称见 PluginPermission（如 cabinet:read_meta、cabinet:write、workspace:rw、storage:kv）。
            黄金模板 1（公开接口解析 → pjm.cabinet.importUrl 分类入库，需要 permissions: ["net:http","cabinet:write"]）：
            {
              "id": "net.example.feedsave",
              "name": "公开接口入库器",
              "description": "解析公开 JSON 接口并把文件导入指定分类",
              "allow_hosts": ["api.example.com"],
              "credential_hosts": [],
              "permissions": ["net:http", "cabinet:write"],
              "script": "function run(input) { var url = input; var r = pjm.cabinet.importUrl('https://api.example.com/file.pdf', { name: 'report.pdf', category: 'others', tags: ['ai-import'] }); return r.ok ? ('已入库:' + r.path) : ('失败:' + r.error); }"
            }
            黄金模板 2（带 Referer 防盗链的多图解析 → pjm.cabinet.importBatch 批量入库，演示 headers 与 <pjm-credential>）：
            {
              "id": "net.example.gallery",
              "name": "图库批量入库",
              "description": "带 Referer 请求头解析图库并批量导入",
              "allow_hosts": ["img.example.com"],
              "credential_hosts": ["img.example.com"],
              "permissions": ["net:http", "cabinet:write"],
              "script": "function run(input) { var r = pjm.cabinet.importBatch([{ url: 'https://img.example.com/a.jpg', headers: { Referer: 'https://img.example.com/', Authorization: '<pjm-credential>' }, category: 'images', tags: ['gallery'] }, { url: 'https://img.example.com/b.jpg', headers: { Referer: 'https://img.example.com/' }, category: 'images', tags: ['gallery'] }]); return r.ok ? ('已导入 ' + r.count + ' 项') : ('失败:' + r.error); }"
            }
            黄金模板 3（纯本地资源柜批处理，无需 net:http；query 按扩展名/大小筛选后改名/移动分类/打标签）：
            {
              "id": "local.example.organizer",
              "name": "本地整理器",
              "description": "按扩展名筛选资源柜文件并批量打标签",
              "allow_hosts": [],
              "credential_hosts": [],
              "permissions": ["cabinet:read_meta", "cabinet:write"],
              "script": "function run(input) { var q = pjm.cabinet.query({ ext: 'pdf', minSize: 1000, limit: 20 }); if (!q.ok) return '失败:' + q.error; var paths = q.items.map(function (i) { return i.path; }); if (paths.length === 0) return '没有匹配的 PDF'; var t = pjm.cabinet.setTags(paths, { add: ['待整理'] }); return t.ok ? ('已打标 ' + t.affected + ' 项，还有更多:' + q.hasMore) : ('失败:' + t.error); }"
            }
            安装后：用 list_plugins 看已装了什么，用 run_plugin 调用（input 是 JSON 字符串）。
            重新提交同一个 id 会覆盖旧插件；用户每次都会重新看到权限清单，所以不要指望偷偷扩权。
            """.trimIndent()
    }
}
