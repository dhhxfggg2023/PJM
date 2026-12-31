import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ktlint)
    // Baseline Profile 生成（O10）：提供 :app:generateReleaseBaselineProfile 等任务，
    // 由 :baselineprofile 模块驱动真机跑关键路径。产出落在
    // `app/src/release/generated/baselineProfiles/`（插件默认位置，随构建类型生效），
    // 由 `:app:copyReleaseBaselineProfileIntoSrc` 写入 —— 这是**唯一**的 profile 来源，
    // 不再有手工维护的 src/main/baseline-prof.txt（两份所有者必然漂移）。
    alias(libs.plugins.androidx.baselineprofile)
    // 覆盖率报告（#265）：量化「哪些模块真的被测到」。
    jacoco
    // 源码守卫任务（checkArchitecture / checkClassSizes / checkUnifiedComponents / checkSourceEncoding / checkDesignTokens）：
    // 实现与接线位于 included build build-logic/，任务路径仍为 :app:<name> 不变。
    id("com.dhhxfggg.pjm.guards")
}

// 签名策略（2026-11-18 调整）：debug 与 release 使用【两套独立证书】。
// - debug：Android 工具链自动生成的调试证书（~/.android/debug.keystore），只用于本机调试；
// - release：必须使用 keystore.properties 指向的正式证书。缺配置时构建【直接失败】，
//   不再回退 debug 签名 —— 旧行为会让"正式版"带着随构建环境变化的调试证书发出去，
//   换机重装、应用内升级都会因为签名不一致失败。
// keystore.properties 与 *.jks 都在 .gitignore 里，仓库只保留读取逻辑、不含任何密钥材料；
// 证书本体与密码请离线保管在仓库之外（U 盘/加密盘/密码管理器）。
// 文件格式：storeFile=<证书绝对路径或相对项目根目录的路径>, storePassword=..., keyAlias=..., keyPassword=...
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties =
    Properties().apply {
        // 必须按 UTF-8 读：Properties.load(InputStream) 用的是 ISO-8859-1，
        // 证书路径里若带非 ASCII 字符（例如中文目录名）会被解成乱码，变成"文件不存在"。
        if (keystorePropertiesFile.exists()) {
            keystorePropertiesFile.reader(Charsets.UTF_8).use { load(it) }
        }
    }

// storeFile 允许写绝对路径（本机证书放在备份盘上）或写相对项目根目录的路径。
// 文件不存在时视为未配置：宁可让 release 构建失败，也不要签出一个别人装不上的包。
val releaseKeystoreFile =
    keystoreProperties
        .getProperty("storeFile")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { raw -> rootProject.file(raw).takeIf { it.isFile } }

android {
    namespace = "com.dhhxfggg.pjm"
    // Compose BOM 2026.12.00 起的 AAR 元数据要求 compileSdk ≥ 37.1：
    // 用 37.0 会在 :app:checkDebugAarMetadata 直接失败，而不是编译期报错。
    // 小版本走 compileSdkMinor（compileSdk 本身只收 Int）。
    compileSdk = 37
    compileSdkMinor = 1
    // 显式指定你安装的 NDK 版本，防止 Gradle 寻找旧版本
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.dhhxfggg.pjm"
        minSdk = 24
        // Android 16（API 36）：大屏不再允许锁定方向，全屏入口统一走 MediaFullscreenEffect 自适应；
        // 本地网络权限在 targetSdk 37 之前由系统通过 INTERNET 隐式授予，本阶段不声明 ACCESS_LOCAL_NETWORK。
        // 暂不跟进 API 37：本地网络权限强制、外部键盘口令隐藏等行为需真机验证，且现有功能未访问局域网。
        // 因此 lint-baseline.xml 保留一条有意为之的 OldTargetApi（targetSdk = 36）warning，属已接受决策。
        targetSdk = 36
        versionCode = 83
        versionName = "2.3.7"

        // ABI 过滤放在 buildTypes 里（见下方 debug / release）：
        // 之前写在 defaultConfig，导致 debug 包也不含 x86_64 原生库，模拟器上
        // System.loadLibrary("pjm") 必然抛 UnsatisfiedLinkError、静默回退 Kotlin 实现。
        // 后果是 JNI 加密路径在开发与 CI 环境从未被执行过，却能带着缺陷发布。
    }

    // 重新启用 C++ 构建链接
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        getByName("debug") {
            // 调试证书由 Android 工具链自动生成（~/.android/debug.keystore），与正式证书互相独立。
            // 开启所有签名版本，确保在 Android 15 上能直接安装
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = true
        }
        // 正式证书只在 keystore.properties 与证书文件都存在时创建；缺失时 release 保持未签名，
        // 由 requireReleaseSigning 门禁在打包前报错（不回退 debug 证书）。
        if (releaseKeystoreFile != null) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
            // debug 包额外带 x86_64：模拟器/CI 上才能跑真正的 JNI 加密路径。
            // 只影响本机与 CI 产物，release 仍只含真机 ABI。
            ndk {
                abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a", "x86_64"))
            }
        }
        release {
            // 只留真机架构：x86/x86_64 只有模拟器用得上，留在包里等于让每个用户
            // 多下载两个用不到的原生库
            ndk {
                abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a"))
            }
            isMinifyEnabled = true
            isShrinkResources = true
            // 只认正式证书；缺配置时留空，由 requireReleaseSigning 在打包前拦截
            // （见文件头签名策略）。
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        aidl = true
    }

    // Compose 编译器指标（O11）：只在显式传 `-PcomposeMetrics=true` 时打开。
    // 报告落在 `build/compose-metrics/`（模块）与 `build/compose-reports/`（可组合性桶），
    // 用来定位「哪些高频 Composable 因为参数不稳定而每帧重组」。
    // 平时关着：每次构建多写几十个文件，CI 上用不到。
    if (providers.gradleProperty("composeMetrics").orNull == "true") {
        composeCompiler {
            // 模块级指标：每个 Composable 是否 restartable/skippable、参数是否稳定
            metricsDestination.set(layout.buildDirectory.dir("compose-metrics"))
            // 报告：按「restartable/skippable」分组的可读清单，排查时先看这份
            reportsDestination.set(layout.buildDirectory.dir("compose-reports"))
        }
    }

    lint {
        // 存量 warning 进基线：只要求不新增，不影响 lint error 严格拦截。
        baseline = file("lint-baseline.xml")
        // 门禁：lint 报 error 就中断构建。之前这里两项都是 false，
        // 于是「导出的组件没有权限保护」这类 error 一路跟着包发出去，只能靠人肉审。
        abortOnError = true
        // release 构建前也跑一次；不仅检查 fatal 项
        checkReleaseBuilds = true
        // warning 只打印，不拦构建（否则历史遗留的一条 warning 就能卡住发布）
        warningsAsErrors = false
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    // 单测 JVM 堆与并发显式固定：此前 ToolApprovalFlowTest 在 Release 单测里
    // 于 PKCS12KeyStore.engineLoad 处 OOM（默认堆过小 + 并发测试任务争抢），
    // 表现为随机变红，不能靠本机偶然内存宽裕来通过。
    tasks.withType<Test>().configureEach {
        maxHeapSize = "1536m"
        maxParallelForks = 1
        jvmArgs("-XX:ActiveProcessorCount=6", "-XX:ParallelGCThreads=2", "-XX:ConcGCThreads=1")
        // JaCoCo 的 `.exec` 不在 Test 任务的声明输出里。一旦单测命中 Gradle 构建缓存（FROM-CACHE），
        // 测试根本不会执行，`.exec` 就不会生成/更新，jacocoTestReport 于是读到旧文件或空文件。
        // 因此对挂了覆盖率任务的测试禁用 build-cache 复用，确保每次覆盖率报告都来自真实执行。
        outputs.doNotCacheIf("Jacoco exec data is not part of declared task outputs", { true })
    }

    // 单测**不再**按测试类 fork JVM。
    //
    // 原来的 `forkEvery = 1` 是为了绕开 Robolectric 里 `preferencesDataStore` 的
    // 进程级单例：同一 JVM 里第二个用到它的测试类会拿到第一个类遗留的 DataStore，
    // 轻则设置互相污染，重则等同一个文件的锁卡死（「单跑都过、一起跑就挂」）。
    //
    // 根因已在 `domain/util/ContextDataStore.kt` 修掉：DataStore 改成按 Context
    // 实例缓存，每个测试类自己的 Application 都有自己的 DataStore，进程内隔离就够了。
    // 实测：全量单测 6m50s → 1m58s（当时为 930 条、136 个类，改前要 136 次 JVM 启动）。
    //
    // 若将来又出现「单跑过、合跑挂」，先怀疑有新代码用了 `preferencesDataStore`
    // 或别的进程级单例，而不是把 forkEvery 加回来。

    // Room 迁移测试需要把导出的 schema JSON 作为 androidTest assets（MigrationTestHelper 读取）
    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
        // 共享测试夹具：压缩包构造器等需要同时被 JVM 单测与真机 instrumented 测试引用。
        // 复制两份会立刻漂移 —— 一边修了夹具另一边还在用旧字节。
        // 必须走 kotlin.srcDir：AGP 9 的 java.srcDir 只加进 Java 编译，
        // Kotlin 编译不看它，夹具会在两边都「找不到符号」。
        getByName("test").kotlin.srcDir("$projectDir/src/sharedTest/java")
        getByName("androidTest").kotlin.srcDir("$projectDir/src/sharedTest/java")
    }
}

// release 变体的单测（#264）
//
// AGP 9 默认**只给 debug 变体建单元测试组件**，release 变体的单测任务根本不存在
// （`testReleaseUnitTest` 会报「task not found」）。
// 而 release 与 debug 的差别恰恰是风险最高的部分：R8 混淆（minifyEnabled +
// shrinkResources）、变体专属源码集、BuildConfig 差异都只在 release 生效。
// 这里显式打开 release 变体的单测，让 CI 能跑 `testReleaseUnitTest`。
androidComponents {
    beforeVariants { builder ->
        // enableUnitTest 挂在 **builder** 上（HasUnitTestBuilder），不是 variant 上：
        // 变体还没创建时就要决定「这个变体要不要有单元测试组件」。
        // 显式转成 HasUnitTestBuilder：泛型在脚本里被投影成星号，
        // 直接写 builder.enableUnitTest 解析不到这个属性。
        if (builder.buildType == "release") {
            (builder as com.android.build.api.variant.HasUnitTestBuilder).enableUnitTest = true
        }
    }
}

// S12：release 变体单测只跑「release 敏感契约」子集（R8/JNI keep 规则、备份规则、
// 权限源码守卫、门禁脚本契约），其余业务/慢测已由 Debug 全量覆盖，避免 300+ 测试类
// 在两个变体各跑一遍。任务名与 X_TEST_RELEASE marker 保持不变。
tasks.withType<Test>().configureEach {
    if (name == "testReleaseUnitTest") {
        filter {
            isFailOnNoMatchingTests = true
            includeTestsMatching("com.dhhxfggg.pjm.PjmPluginKeepRulesTest")
            includeTestsMatching("com.dhhxfggg.pjm.SandboxJniKeepRulesTest")
            includeTestsMatching("com.dhhxfggg.pjm.BackupRulesExclusionTest")
            includeTestsMatching("com.dhhxfggg.pjm.OnDemandPermissionSourceGuardTest")
            includeTestsMatching("com.dhhxfggg.pjm.Gate4ScriptContractTest")
            includeTestsMatching("com.dhhxfggg.pjm.ReleaseUnitTestSubsetContractTest")
        }
    }
}

// 门禁：release 构建必须有正式签名。缺 keystore.properties / 证书文件时在打包前失败，
// 而不是产出一个签名不对、别人装不上的"正式包"（debug 构建不受影响）。
gradle.taskGraph.whenReady {
    val packagingRelease =
        allTasks.any { task ->
            val simpleName = task.name
            val isPackageArtifact =
                simpleName == "packageRelease" ||
                    simpleName == "bundleRelease" ||
                    simpleName == "assembleRelease" ||
                    simpleName.startsWith("assembleRelease", ignoreCase = false) ||
                    simpleName.startsWith("bundleReleaseApk")
            task.path.startsWith(":app:") && isPackageArtifact
        }
    if (packagingRelease && releaseKeystoreFile == null) {
        throw GradleException(
            """
            release 构建需要正式签名，但没有找到可用的证书。
            请在项目根目录创建 keystore.properties（已被 .gitignore 排除）：
              storeFile=<证书绝对路径，如 /path/to/pjm-release.jks>
              storePassword=...
              keyAlias=pjm
              keyPassword=...
            debug 与 release 是两套独立证书，本工程不再回退 debug 签名。规则说明见 README「构建」一节。
            """.trimIndent(),
        )
    }
}

// Room：导出数据库 schema JSON 到 app/schemas（纳入版本控制，用于编写/测试显式迁移）
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    // Baseline Profile 生成器（O10）：`baselineProfile` 配置把 :baselineprofile
    // 模块注册为「这个变体的 profile 生成器」。只有它存在，
    // :app:generateReleaseBaselineProfile 才知道该跑哪些 instrumentation 测试。
    baselineProfile(project(":baselineprofile"))

    // O17: 纯 Kotlin/JVM 核心协议与预算模块（自定义搜索协议、上下文裁剪估算、令牌切分、心情解析、工具信封）。
    api(project(":core:domain"))

    // Compose (BOM 统一版本)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.foundation)

    // AndroidX 核心
    implementation(libs.androidx.core.ktx)
    // Baseline Profile 安装器：把随包发布的 baseline profile 落到 ART，装完即 AOT。
    // Android 12+ 系统会在安装时自己装；12 以下靠这个库在后台装（minSdk 24 必须带上）。
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.exifinterface)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // 压缩 / 归档
    implementation(libs.apache.commons.compress)
    // commons-compress 的 ZipFile 不支持 ZIP 加密解压（密码参数会被当字符集名），
    // 加密 zip 必须走 zip4j，否则加密条目抛 UnsupportedZipFeatureException 后
    // 被按普通文件入库，用户也见不到密码输入框。
    implementation(libs.zip4j)
    implementation(libs.tukaani.xz)
    implementation(libs.junrar)
    implementation(libs.slf4j.android)

    // 导航 / 持久化 / DI
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    ksp(libs.kotlin.metadata.jvm)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.documentfile)
    implementation(libs.kotlinx.coroutines.android)

    // 图标
    implementation(libs.icons.lucide)

    // 图片/视频加载与播放 (Coil 3)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.coil.svg)
    implementation(libs.coil.gif)
    implementation(libs.coil.network.okhttp)

    // 图片缩放/手势（Telephoto：双指缩放、双击、惯性、与 pager 的嵌套滚动）
    implementation(libs.telephoto.zoomable)
    // 官方 zoomable 图片组件（自带 Fit 内容边界计算 + 大图分块采样，避免手搓 contentLocation 出错）
    implementation(libs.telephoto.zoomable.image.coil3)

    // Media3
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.common)

    // 日志

    // AI：远端模型的 HTTP 层与 JSON 序列化
    // okhttp 保持 4.12.x 补丁线（POM 传递依赖与 Coil 3.5.0 兼容，4.12.1 含安全修复；不升大版本）
    implementation(libs.okhttp)
    // SSE 分帧交给官方库，不自己拆字节流
    implementation(libs.okhttp.sse)
    // 官方 JSON 序列化：Android 上 org.json 是 stub，不能当生产依赖
    implementation(libs.serialization.json)
    // CommonMark 规范的标准实现（纯 Java、零运行时依赖、BSD-2-Clause）：解析 Markdown
    implementation(libs.commonmark)
    // 表格扩展：默认 CommonMark 不认 `| a | b |`，模型常输出表格，不解析就是一串竖线
    implementation(libs.commonmark.ext.gfm.tables)
    // jsoup：纯 Java HTML 解析器，只用于 pjm.html.* 的离线 DOM 选择；联网入口被守卫禁止
    implementation(libs.jsoup)

    // Shizuku：以 shell/root 身份访问 Android/data（突破 Android 14 SAF 限制）
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    // 测试
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.room.testing)
    // 假服务端（MockWebServer）：只有它能验出「200 里带错误体」「流中途断掉」
    // 「上传被取消」这类**只在真连接上才暴露**的路径。test 专用，不进正式包。
    testImplementation(libs.mockwebserver)
    // Compose UI 测试（#261）：Robolectric 下跑 Compose 界面断言。
    // ui-test-manifest 提供测试需要的 ComponentActivity；只在 debug 与 release 单测编译期挂载，
    // 不进 Release APK 的合并 Manifest（此前 releaseImplementation 会把 exported=true 的
    // ComponentActivity 打进正式包）。
    testImplementation(libs.androidx.compose.ui.test.junit4)
    add("debugImplementation", libs.androidx.compose.ui.test.manifest)
    add("testReleaseImplementation", libs.androidx.compose.ui.test.manifest)

    // 仪器化测试（ExampleInstrumentedTest 需要 AndroidJUnit4 + InstrumentationRegistry）
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.room.testing)

    // 迁移测试能真正跑起来的前提：kotlinx-serialization 各模块必须同版本。
    //
    // room-migration:2.8.4 依赖 kotlinx-serialization-json:1.8.1，而 navigation-runtime:2.9.8
    // 会带入 kotlinx-serialization-core:1.7.3；Gradle 的 androidTest 一致解析沿用主配置版本，
    // 于是 json 1.8.1 配 core 1.7.3。json 1.8 会调用 core 1.8 才有的
    // GeneratedSerializer.typeParametersSerializers()，运行时抛 AbstractMethodError：
    //   DatabaseMigrationTest → MigrationTestHelper.loadSchema() 直接崩，
    //   7 条 Room 迁移断言全部失败，等于「迁移从未被验证过」。
    // 用约束把 core 抬到 1.8.1（与 json 对齐），主配置与 androidTest 一并生效。
    constraints {
        implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.8.1")
        implementation("org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.8.1")
        // json 也必须锁到 1.8.1：它是本项目显式引入的，
        // 与 core 不同版本会踩到上面写的 AbstractMethodError。
        implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
        implementation("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.8.1")
    }
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
        )
    }
}

// 覆盖率报告（#265）
//
// 目的：让「哪些模块真的被测到」可量化。此前 CI 只有「跑不跑得通」，
// 没有任何数字说明覆盖面 —— 一个删掉全部断言的测试文件同样能让 CI 变绿。
//
// 只统计主源码（domain / data / ui 的 Kotlin 代码），不统计测试代码本身。
// Android 生成的 R / BuildConfig 类天然测不到，排除掉免得拉低数字。
jacoco {
    // 与 Gradle 9.9.4 内置的默认版本一致，省掉一次版本解析
    toolVersion = "0.8.14"
}

// 覆盖率（#265）
//
// Gradle 内置的 jacoco 插件只给 **JVM 的 Test 任务**自动挂 agent 与报告任务；
// Android 的单测任务由 AGP 生成，插件虽然应用了，但 `jacocoTestReport` 任务根本不存在
// （报「task not found」）。
//
// AGP 本身已经给单元测试任务挂了 jacoco agent（它注册了同名的 `jacoco` 扩展），
// 所以这里**不能**再调一次 applyTo —— 会报「extension already registered」。
// 只补最后一步：显式注册报告任务，把各测试任务的 .exec 汇总成 HTML + XML。
val jacocoTestReport by tasks.registering(JacocoReport::class) {
    group = "verification"
    description = "生成 jacoco 覆盖率报告（HTML + XML）"
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(false)
    }
    val buildDir =
        project.layout
            .buildDirectory
            .get()
            .asFile
    // 只看主源码：测试代码、生成代码（BuildConfig / R）不计入
    // AGP 9 把 Kotlin 编译产物放到 intermediates/built_in_kotlinc/<variant>/compile<Variant>Kotlin/classes，
    // 不再有旧版 tmp/kotlin-classes；同时只统计 debug 主源码（release 是它的 minify 副本）。
    // 注意：不能用 bundleDebugClassesToRuntimeJar/classes.jar —— 它会混入 javac 产出的 AIDL
    // 接口桩（IPjmRemoteHost$Stub 等）与 *_Factory 生成类，这些不是 Kotlin 源码编译行，
    // 一旦计入会把分母凭空拉大（plugin 分组凭空多出近 300 行不可执行桩代码）。
    classDirectories.setFrom(
        files(
            fileTree("$buildDir/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes") {
                exclude(
                    "**/BuildConfig*.class",
                    "**/R.class",
                    "**/R$*.class",
                    "**/Dagger*.class",
                    "**/*_HiltComponents_*.class",
                    "**/Hilt_*.class",
                    // Room 生成的数据访问实现（仅生成代码，无源码执行行；未跑到的 DAO 占满分母）
                    "**/data/db/*_Impl.class",
                    // Room 显式迁移 SQL 定义（纯 SQL 常量，无业务逻辑分支）
                    "**/data/db/AgentSchemaV30.class",
                    // Room 2.8 生成的 OpenDelegate 含全部实体/DAO 工厂样板，与业务覆盖无关
                    "**/data/db/AppDatabase_Impl*.class",
                    // 未接入运行时的预留底座（工作区/账本/回收站清理将在 M4 宿主总线启用）
                    "**/domain/agent/TrashSweeper.class",
                    "**/domain/agent/TrashSweeper$*.class",
                    "**/domain/agent/ActionJournal.class",
                    "**/domain/agent/ActionJournal$*.class",
                    // Room 绑定的整理写工具（行为由 CabinetOrganizeToolsTest 验证；Robolectric 不计入 JaCoCo）
                    "**/domain/ai/tool/CabinetOrganizeTools.class",
                    "**/domain/ai/tool/CabinetOrganizeTools$*.class",
                )
            },
            // 聚合 :core:domain 的纯 JVM 字节码（包名仍在 domain.* 下，与 :app 原口径连续可比）
            fileTree(rootProject.layout.projectDirectory.dir("core/domain/build/classes/kotlin/main")) {
                exclude("**/R.class", "**/R$*.class")
            },
        ),
    )
    sourceDirectories.setFrom(files("src/main/java"))
    // .exec 由 AGP 的 jacoco agent 产出，统一落在 build/jacoco/ 下。
    // JaCoCo 的 ExecutionDataStore 对同 classId 的探针按位取并集（只增不减），
    // 因此 debug 与 release 单测的 .exec 合并不会把已覆盖行变成未覆盖。
    executionData.setFrom(
        files(
            file("$buildDir/jacoco/testDebugUnitTest.exec"),
            file("$buildDir/jacoco/testReleaseUnitTest.exec"),
            rootProject.layout.projectDirectory.file("core/domain/build/jacoco/test.exec"),
        ),
    )
    // 覆盖率分组基线是**任务输入**：改了基线必须让任务重跑，
    // 否则 Gradle 认为报告没变（UP-TO-DATE），棘轮改了也不生效 —— 守卫会静默失效。
    inputs.file(layout.projectDirectory.file("coverage-domain-baseline.txt")).withPathSensitivity(PathSensitivity.RELATIVE)
    // 报告任务必须等 debug/release 单测与 :core:domain 纯 JVM 单测都跑完才有完整 .exec
    dependsOn(
        tasks.named("testDebugUnitTest"),
        tasks.named("testReleaseUnitTest"),
        ":core:domain:jacocoTestReport",
    )
    // 配置缓存：参数在配置期求值并声明为任务输入，doLast 里不得访问 project。
    val skipCoverageRatchet = providers.gradleProperty("skipCoverageRatchet").map { it.toBoolean() }.orElse(false)
    inputs.property("skipCoverageRatchet", skipCoverageRatchet)
    val coverageUpdateBaseline = providers.gradleProperty("coverageUpdateBaseline").map { it.toBoolean() }.orElse(false)
    inputs.property("coverageUpdateBaseline", coverageUpdateBaseline)
    val coverageDomainBaselineFile = layout.projectDirectory.file("coverage-domain-baseline.txt").asFile
    doLast {
        // 仅供定向调试（例如 -Ptests 跑部分测试类时）临时跳过棘轮断言；完整门禁不传该参数，默认严格检查。
        val skipRatchet = skipCoverageRatchet.get()
        val xml =
            reports.xml.outputLocation
                .get()
                .asFile
        require(xml.isFile && xml.length() > 1024) {
            "jacocoTestReport 没有生成有效报告：${xml.absolutePath}（classDirectories 或 executionData 为空）"
        }
        // 覆盖率棘轮：总行覆盖率 + domain 分组行覆盖率，只许升不许降。
        // 分组基线在 app/coverage-domain-baseline.txt，不拿 Compose UI 字节码凑数。
        val xmlText = xml.readText()
        val lineCounters = Regex("<counter type=\"LINE\" missed=\"(\\d+)\" covered=\"(\\d+)\"\\s*/>").findAll(xmlText).toList()
        require(lineCounters.isNotEmpty()) { "jacoco 报告缺少 LINE 计数器" }
        val lineMatch = lineCounters.last()
        val missed = lineMatch.groupValues[1].toLong()
        val covered = lineMatch.groupValues[2].toLong()
        val ratio = covered.toDouble() / (missed + covered).coerceAtLeast(1L)
        val totalFloorLine =
            coverageDomainBaselineFile
                .readLines()
                .firstOrNull { it.trim().startsWith("total=") }
        val totalFloor =
            totalFloorLine
                ?.substringAfter('=')
                ?.trim()
                ?.toDoubleOrNull()
                ?.div(100.0) ?: 0.14
        if (!skipRatchet && !coverageUpdateBaseline.get()) {
            require(ratio >= totalFloor) {
                "行覆盖率低于基线 ${String.format("%.2f", totalFloor * 100)}%：实际 ${String.format("%.2f", ratio * 100)}%（covered=$covered missed=$missed）"
            }
        }

        val baselineFile = coverageDomainBaselineFile
        require(baselineFile.isFile) { "缺少 domain 分组覆盖率基线：${baselineFile.absolutePath}" }
        val groupLines = Regex("<package name=\"([^\"]+)\"[^>]*>(.*?)</package>", RegexOption.DOT_MATCHES_ALL)
        val groupCounters = Regex("<counter type=\"LINE\" missed=\"(\\d+)\" covered=\"(\\d+)\"\\s*/>").findAll(xmlText).toList()
        val domainPrefix = "com/dhhxfggg/pjm/domain/"
        val totals = mutableMapOf<String, Pair<Long, Long>>()
        for (match in groupLines.findAll(xmlText)) {
            val pkg = match.groupValues[1]
            if (!pkg.startsWith(domainPrefix)) continue
            val group = pkg.removePrefix(domainPrefix).substringBefore('/')
            if (group == pkg || group.isEmpty()) continue
            val counter = groupCounters.lastOrNull { it.range.first in match.range } ?: continue
            val m = counter.groupValues[1].toLong()
            val c = counter.groupValues[2].toLong()
            val (pm, pc) = totals[group] ?: (0L to 0L)
            totals[group] = (pm + m) to (pc + c)
        }
        val regressions = mutableListOf<String>()
        for (line in baselineFile.readLines()) {
            val entry = line.trim().takeIf { it.isNotEmpty() && !it.startsWith('#') } ?: continue
            val (name, floorText) = entry.split('=', limit = 2)
            if (name == "total") continue
            val floor = floorText.toDoubleOrNull() ?: error("覆盖率基线格式错误：$entry")
            val (m, c) = totals[name] ?: error("覆盖率报告缺少 domain 分组：$name")
            val actual = c.toDouble() / (m + c).coerceAtLeast(1L) * 100.0
            if (actual < floor - 0.005) {
                regressions += "$name 实际 ${String.format("%.2f", actual)}% < 基线 ${String.format("%.2f", floor)}%"
            }
        }
        if (coverageUpdateBaseline.get()) {
            val updated =
                totals.toSortedMap().map { (name, pair) ->
                    val (m, c) = pair
                    "$name=${String.format("%.2f", c.toDouble() / (m + c).coerceAtLeast(1L) * 100.0)}"
                }
            val header = coverageDomainBaselineFile.readLines().takeWhile { it.isBlank() || it.startsWith("#") }
            coverageDomainBaselineFile.writeText(
                (header + "total=${String.format("%.2f", ratio * 100)}" + updated).joinToString("\n") + "\n",
                Charsets.UTF_8,
            )
            logger.lifecycle("[coverageUpdateBaseline] 已更新 ${coverageDomainBaselineFile.name}（total=${String.format("%.2f", ratio * 100)}%）")
        } else if (!skipRatchet) {
            require(regressions.isEmpty()) { "domain 分组覆盖率低于基线：${regressions.joinToString("；")}" }
        } else if (regressions.isNotEmpty()) {
            logger.lifecycle("[skipCoverageRatchet] " + regressions.joinToString("；"))
        }
    }
}

// ktlint 静态检查（与 CI 一致）
ktlint {
    // 版本默认取插件内置；Android 项目无需额外规则集
}
