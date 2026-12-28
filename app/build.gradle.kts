import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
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
        targetSdk = 35
        versionCode = 81
        versionName = "2.3.5"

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
        maxHeapSize = "2g"
        maxParallelForks = 1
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
            task.project.name == "app" &&
                task.name.contains("Release", ignoreCase = true) &&
                (task.name.startsWith("package") || task.name.startsWith("bundle") || task.name.startsWith("assemble"))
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
    implementation(project(":core:domain"))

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
    // ui-test-manifest 提供测试需要的 ComponentActivity。
    // 注意：必须给**所有**变体加，只加 debug 的话 release 变体的单测
    // 会因为「找不到 Activity」而整类失败（#264 要求 release 变体也跑单测）。
    // ui-test-manifest 是 test 专用的空壳 Activity，不进正式包。
    testImplementation(libs.androidx.compose.ui.test.junit4)
    add("debugImplementation", libs.androidx.compose.ui.test.manifest)
    add("releaseImplementation", libs.androidx.compose.ui.test.manifest)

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
    doLast {
        // 仅供定向调试（例如 -Ptests 跑部分测试类时）临时跳过棘轮断言；完整门禁不传该参数，默认严格检查。
        val skipRatchet = project.findProperty("skipCoverageRatchet")?.toString()?.toBoolean() == true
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
        if (!skipRatchet) {
            require(ratio >= 0.11) {
                "行覆盖率低于基线 11%：实际 ${String.format("%.2f", ratio * 100)}%（covered=$covered missed=$missed）"
            }
        }

        val baselineFile = file("coverage-domain-baseline.txt")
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
            val floor = floorText.toDoubleOrNull() ?: error("覆盖率基线格式错误：$entry")
            val (m, c) = totals[name] ?: error("覆盖率报告缺少 domain 分组：$name")
            val actual = c.toDouble() / (m + c).coerceAtLeast(1L) * 100.0
            if (actual < floor - 0.005) {
                regressions += "$name 实际 ${String.format("%.2f", actual)}% < 基线 ${String.format("%.2f", floor)}%"
            }
        }
        if (!skipRatchet) {
            require(regressions.isEmpty()) { "domain 分组覆盖率低于基线：${regressions.joinToString("；")}" }
        } else if (regressions.isNotEmpty()) {
            logger.lifecycle("[skipCoverageRatchet] " + regressions.joinToString("；"))
        }
    }
}

tasks.register("checkArchitecture") {
    group = "verification"
    description = "守卫：domain/data 不得反向依赖 UI 或 Application 入口"
    val root = layout.projectDirectory.dir("src/main/java/com/dhhxfggg/pjm")
    inputs.dir(root)
    doLast {
        val sep = System.getProperty("file.separator")
        val forbidden =
            listOf(
                Regex("^import com\\.dhhxfggg\\.pjm\\.ui\\."),
                Regex("^import com\\.dhhxfggg\\.pjm\\.MainApplication\\b"),
                Regex("^import com\\.dhhxfggg\\.pjm\\.MainActivity\\b"),
            )
        val violations = mutableListOf<String>()
        root.asFile
            .walkTopDown()
            .filter {
                it.isFile &&
                    it.extension == "kt" &&
                    ((it.path.contains("$sep" + "domain" + "$sep")) || (it.path.contains("$sep" + "data" + "$sep")))
            }.forEach { file ->
                file.readLines(Charsets.UTF_8).forEachIndexed { index, line ->
                    if (forbidden.any { it.containsMatchIn(line) }) {
                        violations += "${file.relativeTo(root.asFile).path}:${index + 1}: ${line.trim()}"
                    }
                }
            }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "分层守卫失败：domain/data 不得 import ui、MainApplication 或 MainActivity；请通过接口/作用域所有者注入。\n" +
                    violations.joinToString("\n"),
            )
        }
    }
}

// ktlint 静态检查（与 CI 一致）
ktlint {
    // 版本默认取插件内置；Android 项目无需额外规则集
}

/**
 * 统一组件守卫（E5）：UI 代码不得直接引用 Material 的原生控件。
 *
 * ### 为什么需要这个任务
 * 项目为按钮/芯片/开关建了统一组件（`PjmButtons` / `PjmChip` / `SettingsSwitch`），
 * 但**没有强制使用**：2026-12-06 审计发现裸 `Button`/`TextButton` 有 77 处，
 * 统一组件只被用了 36 处 —— 组件形同虚设。
 *
 * 后果是具体的：改一次 `TextActionButton` 只影响那十几个调用点，
 * 其余几十处纹丝不动，于是「按钮看起来像文本」「边框对比度不足」这类问题
 * 修一处、漏十处，反复出现。
 *
 * ### 为什么用自定义任务而不是 lint 规则
 * Android Lint 的自定义规则要独立模块 + IssueRegistry jar；ktlint 自定义规则集
 * 同样要额外模块并配运行时类路径。两者都要新增一条构建链。
 * 而这个检查的本质只是「扫源码里的 import 行」，用 Gradle 任务几十行就能做完，
 * **不值得为它引入一套依赖**。
 *
 * ### 白名单
 * 统一组件自身必须能引用原生控件，否则它们没法实现；预览页 `ThemeShowcase`
 * 的用途就是逐项展示 Material 原始外观作对照，也豁免。
 */
abstract class UnifiedComponentGuard : DefaultTask() {
    @get:InputDirectory
    abstract val uiSourceDir: DirectoryProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    /** 允许直接引用原生控件的文件（统一组件自身 + 设计对照页） */
    private val allowedFiles =
        setOf(
            "PjmButtons.kt", // 五级按钮 + PjmIconButton 的实现
            "PjmChip.kt", // 芯片的实现
            "PjmCheckbox.kt", // 复选框的实现
            "PjmDivider.kt", // 分隔线的实现
            "PjmProgress.kt", // 进度指示的实现
            "PagerArrowButton.kt", // 翻页箭头的实现
            "PjmTextField.kt", // 输入框的实现
            "PjmSwitch.kt", // 开关配色的实现
            "SettingsComponents.kt", // SettingsSwitch 的实现
            "ThemeShowcase.kt", // 设计对照页：故意展示原始组件
        )

    /**
     * 被守卫的组件 → 应该改用什么。
     *
     * **只列「已经有统一替代品」的**：放没有替代品的组件进来，
     * 守卫会天天误报，最后没人看它，等于没有守卫。
     *
     * 新增统一组件后，把对应条目加到这里，守卫立刻生效。
     */
    private val guarded =
        mapOf(
            "Button" to "PrimaryActionButton / TonalActionButton / DangerActionButton",
            "TextButton" to "TextActionButton",
            "OutlinedButton" to "TonalActionButton（需要可见外形时）",
            "FilledTonalButton" to "TonalActionButton",
            "FilterChip" to "PjmChip",
            "HorizontalDivider" to "PjmDivider",
            "LinearProgressIndicator" to "PjmLinearProgress",
            "CircularProgressIndicator" to "PjmCircularProgress",
            // IconButton 也收口了：统一走 PjmIconButton（带 iconSize / tint 参数）
            "IconButton" to "PjmIconButton",
            "Checkbox" to "PjmCheckbox",
            "OutlinedTextField" to "PjmTextField",
            "Switch" to "SettingsSwitch",
        )

    @TaskAction
    fun check() {
        val violations = mutableListOf<String>()
        val root = uiSourceDir.get().asFile
        root
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.name !in allowedFiles }
            .forEach { file ->
                // 必须同时识别**精确 import** 与**通配 import**。
                // 早期版本只匹配 `import androidx.compose.material3.Button` 这一种写法，
                // 而项目里 20 多个文件写的是 `import androidx.compose.material3.*`，
                // 于是守卫长期报「0 处违规」—— 它根本没在看这些文件，
                // 45 处裸按钮因此一直合法存在。一个永远 PASS 的检查比没有检查更糟：
                // 它让人相信已经收口了。
                var wildcard = false
                file.readLines().forEachIndexed { index, line ->
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("import ")) return@forEachIndexed
                    if (trimmed == "import androidx.compose.material3.*") {
                        wildcard = true
                        return@forEachIndexed
                    }
                    guarded.forEach { (component, replacement) ->
                        if (trimmed == "import androidx.compose.material3.$component") {
                            val rel = file.relativeTo(root)
                            violations += "$rel:${index + 1} 直接引用了 $component —— 改用 $replacement"
                        }
                    }
                }
                if (!wildcard) return@forEach
                // 通配 import 要看**实际调用点**，不能一见 `material3.*` 就报错：
                // 只引入主题类、常量、Modifier 扩展的文件不该被误伤。
                val rel = file.relativeTo(root)
                file.readLines().forEachIndexed { index, line ->
                    val trimmed = line.trim()
                    if (trimmed.startsWith("import ") || trimmed.startsWith("*") || trimmed.startsWith("//")) {
                        return@forEachIndexed
                    }
                    // 去掉行尾注释再判断，避免注释里提到组件名就误报
                    val code = trimmed.substringBefore("//")
                    guarded.forEach { (component, replacement) ->
                        // 调用形态：`Foo(`，且前面不是标识符字符或点号
                        // （排除 `Foo.bar(` 这类限定调用与 `MyFoo(` 这类自定义名字）
                        val pattern = Regex("(?<![\\w.])" + Regex.escape(component) + "\\s*\\(")
                        if (pattern.containsMatchIn(code)) {
                            violations += "$rel:${index + 1} 直接调用了 $component —— 改用 $replacement"
                        }
                    }
                }
            }

        val report = reportFile.get().asFile
        report.parentFile.mkdirs()
        if (violations.isEmpty()) {
            report.writeText("OK: UI 代码未直接引用受守控件\n")
            logger.lifecycle("统一组件守卫：通过（0 处违规）")
        } else {
            report.writeText(violations.joinToString("\n") + "\n")
            violations.forEach { logger.error("统一组件守卫：$it") }
            throw GradleException(
                "发现 ${violations.size} 处直接引用 Material 原生控件。\n" +
                    "统一组件的意义是「改一处就是改全部」，直连会绕过它。\n" +
                    "详见 ${report.absolutePath}",
            )
        }
    }
}

tasks.register<UnifiedComponentGuard>("checkUnifiedComponents") {
    group = "verification"
    description = "守卫：UI 代码不得直接引用受统一组件管理的 Material 控件（E5）"
    // 扫描整个包根而不是只扫 ui/：`MainActivity` 在包根下，
    // 它里面也有裸 Button / OutlinedButton。只扫 ui/ 会漏掉它。
    uiSourceDir.set(layout.projectDirectory.dir("src/main/java/com/dhhxfggg/pjm"))
    reportFile.set(layout.buildDirectory.file("reports/unified-components.txt"))
}

/**
 * 源文件编码守卫：不允许 源码里出现「无法还原的字符」。
 *
 * ### 为什么需要自动检查，而不是靠约定
 * 中文源码一旦被按错编码处理过，坏掉的部分**仍然能编译**（注释不影响语义），
 * 所以编译器不会报错，测试也不会失败。它只在两个地方暴露：
 * 一是人读起来是乱码；二是下游工具按字符偏移定位时算错，例如 lint 直接越界崩溃。
 *
 * 也就是说，这类损坏**没有任何自然的反馈回路**。靠人记得"不要用 shell 改中文文件"
 * 是不够的 —— 那是一条只在出事那一刻才被想起的规则。把它变成构建失败，
 * 才能在提交之前就被拦住。
 *
 * ### 检查什么
 * 三类字符一旦出现就说明编码被破坏过，且**没有正当用途**：
 *  - U+FFFD（替换字符）：解码失败的产物。
 *  - U+E000..U+F8FF（Unicode 私用区）：GBK 用户自定义区的误解码残留。
 *  - U+20AC（欧元符号）：GBK 单字节 0x80 的误解码残留 —— 中文源码里不该有它。
 *
 * 另外检查 KDoc 续行是否丢了 `*` 前缀：那种写法会让注释正文变成代码，是语法错误，
 * 但更常见的坏法是**整段注释被错位**，编译器可能仍然通过。
 */
abstract class SourceEncodingGuard : DefaultTask() {
    @get:InputDirectory
    abstract val sourceRoot: DirectoryProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun check() {
        val violations = mutableListOf<String>()
        val root = sourceRoot.get().asFile
        // 严格解码器：遇到非法 UTF-8 字节立即失败，而不是替换成 U+FFFD 后继续。
        // 用替换模式会让「文件本身不是合法 UTF-8」这个最严重的问题被掩盖成一行字符问题。
        val strictDecoder =
            StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)

        val extensions = setOf("kt", "kts", "xml")
        root
            .walkTopDown()
            .filter { it.isFile && it.extension in extensions }
            .forEach { file ->
                val rel = file.relativeTo(root).invariantSeparatorsPath
                val text =
                    try {
                        strictDecoder.decode(ByteBuffer.wrap(file.readBytes())).toString()
                    } catch (e: Exception) {
                        violations += "$rel 不是合法的 UTF-8（${e.javaClass.simpleName}）—— 文件编码已被破坏"
                        return@forEach
                    }
                // 去掉 BOM 再扫内容，BOM 本身由 .editorconfig 的 charset=utf-8 管
                val body = text.removePrefix("\uFEFF")
                // 行尾符**不允许混用**：同一个文件里既有 LF 又有 CRLF 时，
                // diff 会把整文件都标成改动，真正改了哪几行就看不出来了。
                //
                // 只查混用、不强制全 LF：仓库里个别历史文件本来就是 CRLF，
                // 强制会制造一大批与本次改动无关的重写。
                val crlfCount = body.count { it == '\r' }
                val lfCount = body.count { it == '\n' } - crlfCount
                if (crlfCount > 0 && lfCount > 0) {
                    violations += "$rel 行尾混用（CRLF $crlfCount 行 / LF $lfCount 行）—— 一个文件只能有一种行尾"
                }
                body.split("\n").forEachIndexed { index, rawLine ->
                    val lineNo = index + 1
                    val line = rawLine.removeSuffix("\r")
                    line.forEachIndexed { col, ch ->
                        val code = ch.code
                        val reason =
                            when {
                                code == 0xFFFD -> "替换字符 U+FFFD"
                                code in 0xE000..0xF8FF -> "私用区字符 U+%04X".format(code)
                                code == 0x20AC -> "欧元符号 U+20AC"
                                else -> null
                            }
                        if (reason != null) {
                            violations += "$rel:$lineNo:$col 出现$reason —— 该文件的中文曾被按错编码处理，需按正常 UTF-8 重新写"
                        }
                    }
                }
            }

        val report = reportFile.get().asFile
        report.parentFile.mkdirs()
        if (violations.isEmpty()) {
            report.writeText("OK: 源文件编码正常，无无法还原的字符\n")
            logger.lifecycle("编码守卫：通过（0 处）")
        } else {
            report.writeText(violations.joinToString("\n") + "\n")
            // 同一文件可能命中很多字符，日志里只报前 20 条，完整结果看报告
            violations.take(20).forEach { logger.error("编码守卫：$it") }
            if (violations.size > 20) logger.error("编码守卫：……另有 ${violations.size - 20} 处，详见报告")
            throw GradleException(
                "发现 ${violations.size} 处编码损坏。\n" +
                    "这类字符能通过编译，却会让工具链按字符偏移定位时算错（lint 曾因此越界崩溃）。\n" +
                    "修法：用 UTF-8 正常重写受影响的行，不要用 shell 命令或文本 cmdlet 中转中文。\n" +
                    "详见 ${report.absolutePath}",
            )
        }
    }
}

tasks.register<SourceEncodingGuard>("checkSourceEncoding") {
    group = "verification"
    description = "守卫：源文件必须是合法 UTF-8，且不得含编码损坏残留字符"
    sourceRoot.set(layout.projectDirectory.dir("src/main"))
    reportFile.set(layout.buildDirectory.file("reports/source-encoding.txt"))
}

/**
 * 设计令牌守卫：**棘轮**（ratchet）。
 *
 * ### 为什么是棘轮而不是一句「不许写裸 dp」
 * 全应用 UI 迁移前历史快照（现基线以 app/design-tokens-baseline.txt 为准）：1164 处裸 dp、241 处令牌引用
 * 一处令牌都没用。直接开成「不许新增」会把门禁全线打红，
 * 然后就只剩「关掉它」这一条路 —— 一个永远红的守卫等于没有守卫。
 *
 * 棘轮换一种问法：**不比基线更差**。基线存在 `design-tokens-baseline.txt`，
 * 数字只许往下走：
 *  - 新增的裸 dp 会让总数超过基线 → 门禁红，必须顺手令牌化掉；
 *  - 迁移掉一部分之后用 `-PdesignTokensUpdateBaseline=true` 把基线降下来，
 *    从此不许回升。
 *
 * 这比「只拦新文件」更结实：新文件当然不许写裸 dp，老文件改代码时
 * 也不许在原有 61 处之上再加第 62 处。
 *
 * ### 为什么粒度是总数而不是逐文件
 * 逐文件基线会在「删掉一个文件」「重命名」时整片失效，维护成本高到没人愿意更新，
 * 于是下一次就会有人直接把守卫关掉。总数是稳定的：重构搬动代码不会改变它，
 * 而任何真实的新增都会。
 *
 * ### 为什么只统计间距类，不统计内容尺寸
 * `widthIn(max = 300.dp)`、`heightIn(max = 220.dp)` 这类是**内容约束**，
 * 表达的是「这张图最高多高」，不是「两个东西隔多远」。把它们也塞进令牌，
 * 只会造出一堆 `PjmSpacing.MaxImageHeight` 这种把具体数字改成具体名字的假抽象。
 */
abstract class DesignTokenGuard : DefaultTask() {
    @get:InputDirectory
    abstract val uiSourceDir: DirectoryProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @get:Input
    abstract val blocking: Property<Boolean>

    /**
     * 棘轮基线：数字只许往下走。文件不存在时视为「还没有基线」，只记账不拦。
     *
     * 用 [Internal] + 注册处的 `inputs.file(...).optional()` 而不是
     * `@InputFile @Optional`：后者在文件缺失时仍会被 Gradle 在配置阶段
     * 判定为「声明了却不存在」直接失败 —— 而「还没有基线」正是第一次的合法状态。
     */
    @get:Internal
    abstract val baselineFile: RegularFileProperty

    /** 把当前账单写成新基线（只在明确执行迁移后才有意义） */
    @get:Input
    abstract val updateBaseline: Property<Boolean>

    /** 令牌引用：出现任意一个就算这个文件接入了令牌体系 */
    private val tokenUse = Regex("""PjmSpacing\.|AppShapes\.|PjmIconSize\.|PjmStroke\.|PjmMotion\.|PjmTouchTarget\.""")

    /** 裸 dp 字面量 */
    private val rawDp = Regex("""\b\d+(?:\.\d+)?\.dp\b""")

    /** 内容约束：这些 modifier 里的 dp 是设计意图，不要求令牌化 */
    private val contentConstraint = Regex("""(widthIn|heightIn|requiredWidth|requiredHeight|defaultMinSize)\s*\(""")

    @TaskAction
    fun scan() {
        val root = uiSourceDir.get().asFile

        // ktlint 要求多行参数声明与上方语句隔一个空行
        data class Row(
            val file: String,
            val dp: Int,
            val tokens: Int,
            val lines: Int,
        )

        val rows =
            root
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .map { file ->
                    val text = file.readText()
                    // 内容约束那一行里的 dp 不算「没接入令牌」：它不是间距。
                    val dp =
                        text
                            .lineSequence()
                            .filterNot { contentConstraint.containsMatchIn(it) }
                            .sumOf { rawDp.findAll(it).count() }
                    Row(
                        file = file.relativeTo(root).invariantSeparatorsPath,
                        dp = dp,
                        tokens = tokenUse.findAll(text).count(),
                        lines = text.count { it == '\n' } + 1,
                    )
                }.sortedWith(compareByDescending<Row> { it.dp }.thenBy { it.file })
                .toList()

        val totalDp = rows.sumOf { it.dp }
        val totalTokens = rows.sumOf { it.tokens }
        val untouched = rows.count { it.dp > 0 && it.tokens == 0 }

        val report =
            buildString {
                appendLine("设计令牌账单（裸 dp 字面量 / 令牌引用）")
                appendLine("=".repeat(60))
                appendLine("文件数=${rows.size}  裸dp=$totalDp  令牌引用=$totalTokens  一处令牌都没用的文件=$untouched")
                appendLine()
                rows.filter { it.dp > 0 }.forEach { row ->
                    appendLine("%-48s dp=%-4d 令牌=%-4d 行=%d".format(row.file, row.dp, row.tokens, row.lines))
                }
            }

        val reportFile = reportFile.get().asFile
        reportFile.parentFile.mkdirs()
        reportFile.writeText(report)

        logger.lifecycle("设计令牌：裸dp=$totalDp 令牌引用=$totalTokens 未接入文件=$untouched")
        rows.take(5).forEach { logger.lifecycle("  偏移最大：${it.file}（dp=${it.dp} 令牌=${it.tokens}）") }
        logger.lifecycle("完整账单：${reportFile.absolutePath}")

        val baseline = baselineFile.orNull?.asFile
        if (updateBaseline.get()) {
            // 基线文件放在源码树里而不是 build/：它是**契约**，要跟着提交走。
            // 放进 build/ 会被 clean 清掉，棘轮就每次重建都回到「没有基线」，
            // 于是永远拦不住任何东西。
            val target = baseline ?: error("updateBaseline 需要先配置 baselineFile")
            target.parentFile.mkdirs()
            target.writeText(baselineContent(totalDp, totalTokens))
            logger.lifecycle("设计令牌：基线已更新为 裸dp=$totalDp 令牌引用=$totalTokens（${target.absolutePath}）")
            return
        }

        if (baseline == null || !baseline.isFile) {
            logger.lifecycle("设计令牌：还没有基线（${baseline?.absolutePath ?: "未配置"}），本次只记账不拦截。")
            logger.lifecycle("设计令牌：用 -PdesignTokensUpdateBaseline=true 生成基线后开始棘轮。")
            return
        }

        val (baselineDp, baselineTokens) = readBaseline(baseline.readText())
        // 棘轮只对**裸 dp 总数**扣闸：令牌引用数是随之上升的结果，
        // 它不该被当成独立指标 —— 否则「把一个 16.dp 换成令牌」与
        // 「把两处合并成一处」都能让一个数字变好，却没有一处真的接入了体系。
        if (totalDp > baselineDp) {
            val top = rows.take(5).joinToString("\n") { "  ${it.file}：dp=${it.dp}" }
            throw GradleException(
                "裸 dp 比基线多了 ${totalDp - baselineDp} 处（$baselineDp → $totalDp）。\n" +
                    "新增的间距/圆角/图标尺寸请用 PjmSpacing、AppShapes、PjmIconSize、PjmStroke。\n" +
                    "最需要处理的文件：\n$top\n" +
                    "完整账单：${reportFile.absolutePath}\n" +
                    "确实无法避免时（例如一次性新页面），迁移掉等量的旧裸 dp 后再提交；\n" +
                    "调低基线用 -PdesignTokensUpdateBaseline=true。",
            )
        }
        if (totalDp < baselineDp) {
            logger.lifecycle(
                "设计令牌：比基线少了 ${baselineDp - totalDp} 处（$baselineDp → $totalDp）。" +
                    "用 -PdesignTokensUpdateBaseline=true 把基线降下来，从此不许回升。",
            )
        }
        logger.lifecycle("设计令牌：棘轮通过（基线 $baselineDp，当前 $totalDp）")

        if (blocking.get() && untouched > 0) {
            throw GradleException(
                "还有 $untouched 个 UI 文件一处令牌都没用（详见 ${reportFile.absolutePath}）。\n" +
                    "把间距/圆角/图标尺寸换成 PjmSpacing、AppShapes、PjmIconSize、PjmStroke 后再打开这个闸门。",
            )
        }
    }

    /**
     * 基线文件的内容。
     *
     * 带注释是刻意的：这个文件会被提交、会在 diff 里出现，
     * 看到基线里的 `rawDp=404`（以 `app/design-tokens-baseline.txt` 为准） 的人必须能当场知道「这个数是什么意思、
     * 为什么它只能变小」，否则下一次有人会让它变大而不是去改代码。
     */
    private fun baselineContent(
        rawDp: Int,
        tokens: Int,
    ): String =
        buildString {
            appendLine("# 设计令牌棘轮基线 —— 裸 dp 只许变少，不许变多。")
            appendLine("#")
            appendLine("# 由 :app:checkDesignTokens -PdesignTokensUpdateBaseline=true 生成。")
            appendLine("# 迁移掉一部分裸间距之后再跑一次，把这两个数字降下来并一起提交。")
            appendLine("# 数字变大等于「这一批新增了裸间距」—— 请改代码，不要改这个文件。")
            appendLine("rawDp=$rawDp")
            appendLine("tokenRefs=$tokens")
        }

    /** 读基线；文件被改坏时当作「没有基线」，而不是让门禁以一个看不懂的异常挂掉 */
    private fun readBaseline(text: String): Pair<Int, Int> {
        fun value(key: String): Int =
            text
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("$key=") }
                ?.substringAfter("=")
                ?.trim()
                ?.toIntOrNull()
                ?: 0
        return value("rawDp") to value("tokenRefs")
    }
}

tasks.register<DesignTokenGuard>("checkDesignTokens") {
    group = "verification"
    description = "设计令牌棘轮：裸 dp 不得比 design-tokens-baseline.txt 更多"
    uiSourceDir.set(layout.projectDirectory.dir("src/main/java/com/dhhxfggg/pjm/ui"))
    reportFile.set(layout.buildDirectory.file("reports/design-tokens.txt"))
    // 基线跟着源码走：它是契约，不是构建产物。
    baselineFile.set(layout.projectDirectory.file("design-tokens-baseline.txt"))
    // 一律重跑：这个任务只走一遍源码树，一秒不到。
    // 声明成「可省略的输入」在文件尚不存在时会让 Gradle 在配置阶段就失败，
    // 而「还没有基线」是第一次的合法状态；缓存带来的那点收益不值得为它加分支。
    outputs.upToDateWhen { false }
    updateBaseline.set(
        providers
            .gradleProperty("designTokensUpdateBaseline")
            .map { it.toBoolean() }
            .orElse(false),
    )
    blocking.set(
        providers
            .gradleProperty("designTokensBlocking")
            .map { it.toBoolean() }
            .orElse(false),
    )
}

/**
 * 大类/文件行数棘轮（checkClassSizes）。
 *
 * ### 为什么需要它
 * 项目变大后，真正拖慢 AI 和人的不是文件总数，而是单文件不断膨胀：
 * 每次改动都要重新读懂整份大文件，重构风险与上下文成本一起上升。
 * 靠“记得别写太长”没有反馈回路；这个守卫把“只许变小、不许变大”变成构建失败。
 *
 * ### 规则
 * - 统计 `src/main/java/**/*.kt` 的行数；测试源码不计入。
 * - 超过 [threshold] 的新文件直接失败：请拆成职责更小的文件/协作者。
 * - 基线 `class-sizes-baseline.txt` 逐文件记录当前上限：已有大文件只许减少，
 *   任何增长都会失败；拆小后用 `-PclassSizesUpdateBaseline=true` 收紧基线。
 * - 基线只是存量债务清单，不是新增大文件的许可证。不要为了让它变绿而调高数字。
 */
abstract class ClassSizeGuard : DefaultTask() {
    @get:InputDirectory
    abstract val sourceRoot: DirectoryProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @get:Internal
    abstract val baselineFile: RegularFileProperty

    @get:Input
    abstract val updateBaseline: Property<Boolean>

    @get:Input
    abstract val threshold: Property<Int>

    @TaskAction
    fun check() {
        val root = sourceRoot.get().asFile
        val limit = threshold.get()
        val rows =
            root
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .map { file ->
                    val text = file.readText(Charsets.UTF_8)
                    val lines = countLines(text)
                    file.relativeTo(root).invariantSeparatorsPath to lines
                }.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
                .toList()
        val over = rows.filter { it.second > limit }
        val baseline = baselineFile.orNull?.asFile
        if (updateBaseline.get()) {
            val target = baseline ?: error("updateBaseline 需要先配置 baselineFile")
            target.parentFile.mkdirs()
            target.writeText(baselineContent(over, limit))
            logger.lifecycle("类大小：基线已更新（阈值 $limit，收录 ${over.size} 个文件，${target.absolutePath}）")
            return
        }
        val baselineMap = if (baseline != null && baseline.isFile) readBaseline(baseline.readText()) else emptyMap()
        val violations = mutableListOf<String>()
        over.forEach { (path, lines) ->
            val allowed = baselineMap[path]
            when {
                allowed == null ->
                    violations += "$path：$lines 行，超过阈值 $limit 行，且不在基线中 —— 请拆成职责更小的文件/协作者"
                lines > allowed ->
                    violations += "$path：$lines 行，比基线 $allowed 行多 ${lines - allowed} 行 —— 大文件只许变小，新逻辑请拆到新文件"
            }
        }
        val report =
            buildString {
                appendLine("类大小账单（阈值 $limit 行）")
                appendLine("=".repeat(60))
                appendLine("Kotlin 文件数=${rows.size}  超过阈值=${over.size}  基线条目=${baselineMap.size}")
                appendLine()
                over.forEach { (path, lines) ->
                    val allowed = baselineMap[path]
                    val mark =
                        when {
                            allowed == null -> "新增超限"
                            lines > allowed -> "超过基线 +${lines - allowed}"
                            else -> "基线=$allowed"
                        }
                    appendLine("%-58s %4d 行  %s".format(path, lines, mark))
                }
                if (baselineMap.isNotEmpty()) {
                    appendLine()
                    appendLine("可收紧的基线条目：")
                    baselineMap.toSortedMap().forEach { (path, allowed) ->
                        val current = rows.firstOrNull { it.first == path }?.second
                        when {
                            current == null -> appendLine("  $path：文件已不存在，可从基线移除")
                            current <= limit -> appendLine("  $path：已降到阈值内（$current 行），可从基线移除")
                            current < allowed -> appendLine("  $path：比基线少 ${allowed - current} 行（$current < $allowed），可收紧")
                        }
                    }
                }
            }
        val reportFile = reportFile.get().asFile
        reportFile.parentFile.mkdirs()
        reportFile.writeText(report)
        logger.lifecycle("类大小：阈值=$limit 超过阈值=${over.size} 个文件，完整账单：${reportFile.absolutePath}")
        over.take(5).forEach { (path, lines) -> logger.lifecycle("  最大：$path（$lines 行）") }
        if (violations.isNotEmpty()) {
            violations.take(20).forEach { logger.error("类大小守卫：$it") }
            if (violations.size > 20) logger.error("类大小守卫：……另有 ${violations.size - 20} 处，详见报告")
            throw GradleException(
                "发现 ${violations.size} 处类大小回归。\n" +
                    "规则：超过 $limit 行的新文件必须拆分；基线内的大文件只许缩小，不许增长。\n" +
                    "拆小后用 -PclassSizesUpdateBaseline=true 收紧基线并一起提交。\n" +
                    "完整账单：${reportFile.absolutePath}",
            )
        }
        logger.lifecycle("类大小：棘轮通过（阈值 $limit，基线 ${baselineMap.size} 条）")
    }

    private fun countLines(text: String): Int {
        if (text.isEmpty()) return 0
        val newlines = text.count { it == '\n' }
        return if (text.endsWith('\n')) newlines else newlines + 1
    }

    private fun baselineContent(
        over: List<Pair<String, Int>>,
        limit: Int,
    ): String =
        buildString {
            appendLine("# 大类/文件行数棘轮基线 —— 只许变小，不许变大。")
            appendLine("#")
            appendLine("# 由 :app:checkClassSizes -PclassSizesUpdateBaseline=true 生成。")
            appendLine("# 阈值：单个 Kotlin 文件 $limit 行（仅统计 app/src/main/java 下的生产源码）。")
            appendLine("# 每行格式：相对 app/src/main/java 的路径=允许的最大行数。")
            appendLine("# 新文件超过阈值会直接失败；基线内文件只许减少，拆小后请重新生成基线并提交。")
            appendLine("# 不要为了让新增代码通过而调高这里的数字 —— 请拆到新文件/协作者。")
            over.forEach { (path, lines) -> appendLine("$path=$lines") }
        }

    private fun readBaseline(text: String): Map<String, Int> =
        text
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val index = line.lastIndexOf('=')
                if (index <= 0) {
                    null
                } else {
                    val path = line.substring(0, index).trim()
                    val lines = line.substring(index + 1).trim().toIntOrNull()
                    if (lines == null) null else path to lines
                }
            }.toMap()
}

tasks.register<ClassSizeGuard>("checkClassSizes") {
    group = "verification"
    description = "大类守卫：已有大文件只许缩小，新文件不得超过 500 行"
    sourceRoot.set(layout.projectDirectory.dir("src/main/java"))
    reportFile.set(layout.buildDirectory.file("reports/class-sizes.txt"))
    baselineFile.set(layout.projectDirectory.file("class-sizes-baseline.txt"))
    threshold.set(500)
    outputs.upToDateWhen { false }
    updateBaseline.set(
        providers
            .gradleProperty("classSizesUpdateBaseline")
            .map { it.toBoolean() }
            .orElse(false),
    )
}
