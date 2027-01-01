# AGENTS.md — PJM 仓库协作指南（给 AI 与人类开发者）

本文件是进入本仓库的入口地图与硬约束。**动手前先读这里**；产品功能与安全模型看 [README.md](README.md)，版本记录看 [CHANGELOG.md](CHANGELOG.md)。

## 1. 项目是什么

PJM（Private Cabinet Manager）是一个 Android 本地资源柜应用：文件导入、加密容器（`.pjm`）、阅读器、媒体查看、AI 助手（工具调用/审批）、与电脑端传输、应用接管等。核心模块：

```
app/src/main/java/com/dhhxfggg/pjm/
├── data/                # Room 数据库、实体、DAO、仓库实现
│   ├── db/              #   AppDatabase（显式迁移）+ 各 DAO
│   ├── model/           #   FileEntity / Chat* / Settings 等实体
│   └── repository/      #   FileRepositoryImpl 等
├── domain/              # 纯业务逻辑，不依赖 UI / Application
│   ├── ai/              #   对话编排、工具、审批闸门、服务商协议、记忆/摘要/知识
│   ├── capability/      #   能力注册与工具装配
│   ├── net/             #   分段下载等网络逻辑
│   ├── reader/          #   电子书解析、编码、章节、分页
│   ├── sandbox/         #   QuickJS 插件运行时与 HTTP 桥
│   ├── service/         #   后台服务（播放、接管、导入）
│   ├── shizuku/         #   特权文件服务与桥接
│   ├── transfer/        #   与电脑端的传输通道
│   └── util/            #   容器/加密、资源柜、扫描查重、缩略图、更新、日志等
├── di/                  # Hilt 模块与能力装配
└── ui/                  # Jetpack Compose UI
    ├── component/       #   统一封装组件（按钮/输入框/对话框/图标等）
    ├── navigation/      #   路由与预测性返回
    ├── screen/          #   各功能页面（chat/reader/viewer/settings/…）
    ├── theme/           #   设计令牌与主题
    └── viewmodel/       #   页面状态与控制器
app/src/main/cpp/        # JNI 字节变换实现
app/src/test/            # JVM / Robolectric 单测（当前 393 个 *Test.kt；测试条数以 test-results XML 为准）
app/src/androidTest/     # 设备测试（原生路径、数据库迁移）
app/schemas/             # Room schema JSON（入库，迁移测试使用）
tools/                   # 仓库级辅助脚本（见 tools/verify.bat）
baselineprofile/         # Baseline Profile 生成器 + Macrobenchmark（com.android.test，不进正式包）
core/domain/              # 纯 Kotlin/JVM 模块 :core:domain（O17）：自定义搜索协议、上下文裁剪估算、令牌切分、心情解析、消息/工具信封
```

**分层方向**：`ui → domain → data`（`:app` 依赖纯 Kotlin/JVM 底座模块 `:core:domain`，其包名仍为 `com.dhhxfggg.pjm.domain.*`）。`domain` 与 `data` **不得** import `ui`、`MainApplication`、`MainActivity`（`:app:checkArchitecture` 机械拦截）；需要回调/作用域时通过接口或作用域所有者注入。

## 2. 常用入口（先看这些文件）

| 要改什么 | 入口 |
|---|---|
| 应用启动 / 全局初始化 | `MainApplication.kt`、`MainActivity.kt` |
| 依赖注入 / 工具装配 | `di/AppModule.kt`、`di/CapabilityModule.kt`、`di/AppActionModule.kt` |
| AI 对话编排 | `domain/ai/ChatService.kt`（门面）；附件 `ChatAttachmentPreparer.kt`；工具执行 `ChatToolRunner.kt`；回答落库 `ChatAnswerStore.kt`；模型/截断 `ChatModels.kt` |
| 远端模型协议 | `domain/ai/RemoteAiProvider.kt`（HTTP/SSE 编排）；`RemoteAiProtocol.kt`（消息/请求/错误辅助）；`RemoteAiResponseParser.kt`（分块与用量解析）；`RemoteRequestVariants.kt`（降级梯度） |
| 工具与审批 | `domain/ai/tool/`（工具实现与注册）；`domain/ai/gate/`（策略闸门）；`domain/ai/ChatApprovalCoordinator.kt`、`SessionGrants.kt` |
| 资源柜读写/维护 | `domain/util/CabinetManager.kt`（门面、共享锁、缓冲池）；`CabinetMaintenanceOps.kt`（提取/删除/全量同步/迁移）；`CabinetScanner.kt`（完整性/查重/指纹）；`IngestionEngine.kt`（入库）；`CabinetPackager.kt`（打包） |
| 加密容器 | `domain/util/CryptoUtils.kt`、`SevenZipUtils.kt`、`SplitArchive*.kt` |
| 阅读器 | `ui/screen/ReaderScreen.kt`（状态与正文渲染）；`ReaderPaginationEffect.kt`（分页副作用）；`ReaderPanels.kt`/`ReaderSettingsOverlay.kt`（面板）；`domain/reader/`（解析/编码/分页算法） |
| 设置页 | `ui/screen/SettingsScreen.kt`（页面编排）；`SettingsDialogHosts.kt`（全局对话框）；`SettingsSections.kt` 等分区；`ui/viewmodel/SettingsViewModel.kt` 与各 Controller |
| 聊天界面 | `ui/screen/chat/`、`ui/viewmodel/ChatViewModel.kt` |
| 导航与返回 | `ui/navigation/Navigation.kt`、`ui/screen/SettingsPage.kt`（设置层级表） |

## 3. 构建与验证

### 3.1 本机命令

- **统一用 `app\build\g.bat :app:<task>`**（转发到 `tools/scripts/g.bat` → `Invoke-Gate.ps1`，自动解析 JDK 并走标准 wrapper）。`app/build/` 只是转发副本，权威脚本在 **`tools/scripts/`**（已纳入 Git，含本机自愈 `restore.bat`）；根 `gradlew.bat` 的 `CLASSPATH` 已修复也可直接调用。
- **完整门禁**：`app\build\gate4.bat`，**必须串行**（并行会破坏 jacoco `.exec`）。结果看 `X_*` marker，不要只看控制台末尾。为减少 Gradle 守护进程/配置开销，脚本把任务合并为 **4 次串行 Gradle 调用**（分组配置在 `tools/scripts/gate4-groups/*.json`，分别对应编译+ktlint、5 项守卫、Debug/Release 单测+覆盖率、Lint+Release 打包；分组内带 `--continue` 保证后续检查照常执行，不加 `--parallel`），再由 `Run-GateGroup.ps1` 解析每个 Gradle 任务的实际执行状态，按固定顺序输出全部 12 个 `X_*` marker。完整覆盖：编译 → ktlint → 统一组件 → 编码 → 架构 → 设计令牌 → 类大小 → Debug 单测 → Release 单测 → 覆盖率 → Lint → Release R8 打包（marker 顺序与 `tools/scripts/gate4.bat` 一致）。
- **定向验证（推荐日常用）**：`tools\verify.bat`（Gradle 失败时正确返回非 0 退出码，可用 `test --tests "完整包名.类名"` 跑单类）
  - `tools\verify.bat compile` — 编译 Debug 主/单测源码 + ktlint
  - `tools\verify.bat guards` — 架构/类大小/统一组件/编码/设计令牌守卫
  - `tools\verify.bat test --tests "com.dhhxfggg.pjm.XxxTest"` — 只跑指定测试
  - `tools\verify.bat all` — 编译 + 守卫 + Debug 单测（发版前仍须跑完整 `gate4.bat`）
- 单个测试也可直接：`cmd /c "app\build\g.bat :app:testDebugUnitTest --tests ""com.dhhxfggg.pjm.XxxTest"""`。测试结果核对 `app/build/test-results/testDebugUnitTest/*.xml` 的 `tests/failures/errors`，不要靠控制台估算。
- 只改几行时不要动辄全量；**收尾前必须跑完整门禁**（涉及 R8、Manifest、依赖、Room 迁移、UI 交互时还要按需加设备测试）。

### 3.2 验证节奏

1. 单步开发：`verify.bat compile` + 相关测试类。
2. 功能/修复收尾：`verify.bat all` 或完整 `gate4.bat`。
3. 发版前 / 涉及 R8、Manifest、依赖、Room 迁移：完整 `gate4.bat`，并在涉及 UI 交互、Room 迁移或系统服务时按需跑 `app\build\gate-device.bat`。

### 3.3 设备测试（本机硬约束）

- 只允许通过 `app\build\gate-device.bat` 运行设备测试；禁止直接跑 `connected*` Gradle 任务（会部署到全部在线设备）。
- 所有 adb 命令走 `app\build\adb.bat`，禁止直接调 `adb.exe`。它固定 `emulator-5554`；发现 MuMu（`127.0.0.1:16416`）时**停手，不做任何读写**。
- 模拟器在线时直接复用 `emulator-5554`，不要重复拉起；设备门禁结束后会卸载应用，属预期。

## 4. 机械守卫（写代码前知道它们存在）

| 任务 | 守什么 | 说明 |
|---|---|---|
| `:app:checkArchitecture` | 分层方向 | `domain/data` 不得 import `ui`、`MainApplication`、`MainActivity` |
| `:app:checkClassSizes` | **大类/文件行数棘轮** | `app/src/main/java` 下 Kotlin 文件超过 **500 行**的新文件直接失败；基线 `app/class-sizes-baseline.txt` 内的大文件**只许缩小**，增长即失败。拆小后用 `-PclassSizesUpdateBaseline=true` 收紧基线并提交；不要为了过新代码而调高数字 |
| `:app:checkUnifiedComponents` | 统一组件 | UI 不得直接用 Material 原生按钮/开关/输入框等，走 `ui/component` 封装（白名单见 `app/build.gradle.kts` 的 `UnifiedComponentGuard`） |
| `:app:checkSourceEncoding` | 源文件编码 | 必须合法 UTF-8，无 U+FFFD / 私用区 / 欧元符号残留，不混用 CRLF/LF |
| `:app:checkDesignTokens` | 设计令牌棘轮 | 裸 dp 总数不得高于 `app/design-tokens-baseline.txt`；间距/圆角/图标尺寸用 `PjmSpacing` 等令牌。迁移降低后用 `-PdesignTokensUpdateBaseline=true` 更新基线 |

**类大小棘轮怎么用**：新增逻辑优先放到已有协作者或新文件；确需改动基线内大文件时，尽量同时拆出等量逻辑让行数不增长。拆小/删除文件后跑 `cmd /c "app\build\g.bat :app:checkClassSizes -PclassSizesUpdateBaseline=true"` 收紧基线。当前基线是存量债务清单（40 个文件，以 `app/class-sizes-baseline.txt` 为准），不是新增大文件的许可证。

## 5. 编码与工具约定

- 读写含中文的源文件一律走 UTF-8 专用工具（`read` / `edit` / `apply_patch` / `write`），**不要用 shell 管道、重定向、here-string 或文本 cmdlet 中转**；`.ps1` 注释只用 ASCII（PowerShell 5.1 会把无 BOM UTF-8 当 ANSI 读）。
- 编辑前先读文件；跨区域改动优先用补丁；每个文件保持原有行尾（仓库检查混用）。
- ktlint 规则较严：import 字典序、链式调用换行、无多余空行、文件以换行结尾。改完跑 `ktlintFormat` 或按报错修。
- 测试坑：Robolectric 主 Looper 为 PAUSED，等异步状态用 `Thread.sleep` 让出 CPU，**不要** idle（会与 DataStore 写互锁）。DataStore 按 Context 缓存，单测不要加回 `forkEvery = 1`。测试若依赖 Activity/声明，记得覆盖 release 源集（门禁会跑 `:app:testReleaseUnitTest`）。覆盖率注意：AGP 的 JaCoCo agent 在 **Robolectric** 下因字节码被改写（classId 偏移）**不计入行覆盖**，要提升覆盖率棘轮须写纯 JVM 单测（如 `SegmentedDownloaderTest`）；`jacocoTestReport` 统计 `built_in_kotlinc` 纯 Kotlin 字节码（不要换成混入 AIDL/Hilt 生成类的 `classes.jar`）。另外 `Test` 任务已禁用构建缓存复用（`.exec` 不在声明输出里，FROM-CACHE 会跳过测试导致覆盖率变 0）。
- 不要修改 `.git` 历史、不要强推、不要动签名凭据；发布/推送/改历史前先读本机发布流程（见用户级技能说明）。
- **发布后必须确认 GitHub Actions 绿灯**：push/tag/Release 后要等这次提交的 CI 运行结束并核对结论为 success（失败要查日志修复、重新验证后再发布），不能只看本机门禁通过就宣布发布完成。可用 `powershell -NoProfile -ExecutionPolicy Bypass -File tools/scripts/check-ci.ps1` 等待并校验当前 HEAD 的 CI 结论（退出码 0=成功，1=失败，2=超时/错误）。

## 6. 硬红线（不可破坏的契约）

- `.pjm` 容器格式、magic、XOR 密钥流 **不可变**。
- 资源柜目录名 `pjm_vault/` **不可变**。
- 导航路由是外部契约，不要随意改名/删除。
- Room 改动 = `version + 1` + 显式 Migration + 提交 `app/schemas/.../N.json` + 迁移测试。
- Release 启用混淆（R8）：改动/新增 JNI 桥接（`CryptoUtils`、`QuickJsEngine` / `HostHttpBridge`）或反射入口（`domain.shizuku`、`IFileBridgeService`）时，同步核对 `app/proguard-rules.pro` 与 keep 守卫测试。
- 行为修复与守卫必须附带**验证过会红**的回归测试；工具间字符串参数（如清单 path 与下游读写删工具）要有贯通性测试。
- 产品代码（`domain/`、`data/`）不得依赖 UI 或 Application 入口；不要把业务规则写进 Composable。
- **权限按需申请**：首启不得出现权限门卫、不得自动跳系统权限设置页；日常导入走系统选择器/SAF（零存储权限），接管/目录浏览等存储权限只在用户主动使用对应功能并点击授权入口时申请（`OnDemandPermissionSourceGuardTest` 守护）。

## 7. AI 协作方式（重要）

- **先定位再改**：先读入口文件、调用链与相关测试，再说明要改哪些文件、为什么。不要凭文件名猜实现。
- **小步切片**：先抽纯逻辑/补测试 → 再迁移调用方 → 再删旧实现 → 最后跑门禁提交。每个切片都应可编译、可验证、可回滚。
- **单一事实来源**：常量、状态、层级表只保留一个所有者；重构搬动代码时同步更新所有引用与源码级守卫测试（例如 `AiSentPayloadTest` 的路径断言）。
- **不要用行为变化换结构整洁**：拆类/重构保持公开与内部 API 稳定；需要改行为时单独提交并带回归测试。
- **控制文件规模**：新文件尽量控制在 300 行内；绝不超过 500 行阈值。大文件只许拆，不许继续膨胀。
- **提交前**：跑完整 `gate4.bat` 或与改动范围匹配的验证；`git status` 确认没有临时文件/构建产物；提交信息写清动机与范围。不要 push/tag，除非用户明确要求。
- 本仓库本机私有资料（`docs/`、`tools/pjm-build/`、`.dsh/`、`.agents/`）已被 `.gitignore` 排除，不要把它们当仓库内容引用或强行提交。

## 8. 快速命令卡

```bat
:: 编译 + 风格
tools\verify.bat compile

:: 全部守卫（架构 / 类大小 / 组件 / 编码 / 设计令牌）
tools\verify.bat guards

:: 只跑一个测试类
tools\verify.bat test --tests "com.dhhxfggg.pjm.ChatServiceTest"

:: 编译 + 守卫 + Debug 单测
tools\verify.bat all

:: 完整门禁（串行，发版前必跑）
app\build\gate4.bat

:: 收紧类大小基线（仅在拆小/删除大文件后）
cmd /c "app\build\g.bat :app:checkClassSizes -PclassSizesUpdateBaseline=true"
```
