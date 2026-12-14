package com.dhhxfggg.pjm.domain.sandbox

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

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
@Serializable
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
    @SerialName("allow_hosts")
    val allowHosts: List<String> = emptyList(),
    /** 允许注入凭据的主机；必须是 [allowHosts] 的子集 */
    @SerialName("credential_hosts")
    val credentialHosts: List<String> = emptyList(),
    /** JS 源码；约定导出一个 run(input) 函数作为入口 */
    val script: String,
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

        val normalizedHosts = allowHosts.map { it.trim().lowercase() }
        if (normalizedHosts.any { it.isEmpty() }) problems += "allow_hosts 里有空项"
        if (normalizedHosts.any { it.contains('*') }) {
            problems += "allow_hosts 不支持通配符，请逐个列出主机"
        }

        // 凭据范围必须被访问白名单包住：否则声明了却永远取不到，是误导
        val normalizedCreds = credentialHosts.map { it.trim().lowercase() }
        normalizedCreds.filterNot { it in normalizedHosts }.forEach { host ->
            problems += "credential_hosts 里的 " + host + " 不在 allow_hosts 中"
        }
        return problems
    }

    fun normalizedAllowHosts(): Set<String> = allowHosts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    fun normalizedCredentialHosts(): Set<String> = credentialHosts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    /**
     * 给 AI 看的插件编写规范。
     *
     * 放在这里而不是工具里，是为了让规范和 [validate] 共享同一个所有者：
     * 规则改了规范跟着改，不会出现「文档说可以、校验说不行」。
     * 人不用读它 —— 它会被 get_plugin_spec 原样交给模型。
     */
    companion object {
        val AI_SPEC: String =
            """
            插件是让 PJM 学会新能力的脚本，只要你写出 manifest，用户安装一次后你就能直接用。
            字段：
            - id：稳定标识，字符串，非空。同名再次安装视为升级。用反向域名式命名，如 net.example.bili。
            - name：给用户看的名字，非空。
            - description：一句话说清这个插件做什么，非空。用户靠这句话决定是否安装，必须诚实。
            - allow_hosts：允许访问的主机数组，精确匹配，逐项列出，不支持通配符。
            - credential_hosts：允许注入凭据的主机数组，必须是 allow_hosts 的子集；只列真正需要登录的域。
            - script：JS 源码字符串，必须定义 run(input) 函数，返回字符串。input 是 JSON 字符串参数。
            硬规则：
            1. 只写纯 JS。没有 eval、Function、require、fetch、文件系统、进程；不能使用 Promise。
            2. 网络只能走 http.request(url, opts)。opts 可含 method、headers、body；返回对象有 ok/status/body/url，失败时有 error。
            3. 访问 allow_hosts 之外的主机会被拒绝；没列进 credential_hosts 的主机不会带凭据。
            4. 请求头值写 <pjm-credential> 表示使用这个主机已保存的凭据。不要拼接、不要改写到别处；你看不到明文。
            5. 脚本在 10 秒内必须返回，内存上限 8MB，单响应 2MB、累计 10MB、最多 30 次请求、5 跳重定向。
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
            """.trimIndent()
    }
}
