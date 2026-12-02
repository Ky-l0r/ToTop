import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.android.junit5)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

// 静态检查配置（方案 9.2：ktlint 与 detekt 零 error）
ktlint {
    version.set(libs.versions.ktlintCli.get())
    android.set(true)
    ignoreFailures.set(false)
    filter {
        exclude { element -> element.file.path.contains("generated") }
    }
}

detekt {
    buildUponDefaultConfig = true
    parallel = true
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
    ignoreFailures = false
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    jvmTarget = "17"
    reports {
        html.required.set(true)
        xml.required.set(true)
        txt.required.set(false)
        sarif.required.set(false)
    }
}

// 签名信息仅从 local.properties 读取，绝不入库
val localProperties: Properties =
    Properties().apply {
        val file = rootProject.file("local.properties")
        if (file.exists()) {
            file.inputStream().use { load(it) }
        }
    }
val releaseStoreFile: String? = localProperties.getProperty("RELEASE_STORE_FILE")
val releaseStorePassword: String? = localProperties.getProperty("RELEASE_STORE_PASSWORD")
val releaseKeyAlias: String? = localProperties.getProperty("RELEASE_KEY_ALIAS")
val releaseKeyPassword: String? = localProperties.getProperty("RELEASE_KEY_PASSWORD")

// 把 RELEASE_STORE_FILE 展开成候选路径列表（按优先级排序）。
// 相对路径有两种合理语义，都要保留：
// 1. 相对模块目录 app/：与 local.properties.example 的 ../keystore/release.jks 一致；
// 2. 相对仓库根目录：CI 把 release.jks 落在根目录，local.properties 里写的是裸文件名。
// 必须在顶层先算好：android {} 块里的 file() 以模块目录为基准，
// 旧写法因此把根目录的 release.jks 拼成了 app/release.jks，assembleRelease 静默产出 unsigned 包。
val releaseStoreFileCandidates: List<File> =
    releaseStoreFile?.let { raw ->
        val candidate = File(raw)
        if (candidate.isAbsolute) listOf(candidate) else listOf(File(projectDir, raw), File(rootDir, raw))
    } ?: emptyList()

android {
    namespace = "com.totop.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.totop.app"
        minSdk = 24
        targetSdk = 34
        // 0.3.0 那一轮只写了 Changelog 没动版本号，包体仍自称 0.2.0，
        // 出问题时无法从包反查到对应改动，这里一并补齐。
        // 0.4.0：第六轮真机反馈（视觉直读、一次对话一题、语音输入、启动与页面过渡、框选修缺陷）。
        // 0.6.0：复习资料重做为章节化长文，并加上「以往的复习资料」本地存档。
        // 0.6.1：模型输出抢救式解析（围栏/前言/裸换行/多余逗号/LaTeX 非法转义）+ 按阶段给输出预算。
        // 0.6.2：复习资料改通用解法/去星号/化学下标/时政人物/六七页/例题；资料库可看截图；补拍入库就地回执。
        // 0.6.3：复习资料正文接入轻数学记号（下标/上标/分式/根号），屏上与 PDF 同一套排版；正文改 16sp 并合并段落。
        // 0.7.0：自检示范与核对计入掌握度（DB v7）、陪伴笔记进复习资料、拍完即检、变式刷题与过关、
        //        首帧骨架、单模型配置、千问流式语音转写。
        // 0.8.0：易错题状态由五态收成四态（不再有「待校对」），配色重排；公式与星号渲染兜底修复；
        //        理解与「这题我不会」统一入口；笔记分类与卡点笔记板块（DB v9）；
        //        方法卡按知识点归纳、攒够 3 道同类题后整卡重写一次（DB v10）；加号菜单可要解法。
        // 0.9.0：基线抬到这里，之后每次推送只动第三位（AGENTS 3.2.1）。本轮含：导入标准答案并复写错题本（DB v11 复写来源）、
        //        资料库只收导入答案（DB v12 origin）、错题本去状态、知识点去图表、巩固练习重做（选择页/题型/自评落日志）、
        //        首页三块、陪伴页去计时、学情与复习资料按科目收敛、记住输入方式。
        // 0.9.2：练习自评后立即重算掌握度（「仍不懂」也要立刻反映）；拍题页模式改为二选一卡片。
        // 0.9.1：移除学习时长（概览三项、陪伴页计时链全删）。
        // 0.9.2：公式宿主裁剪 + 截完图清空页面（顶栏曾压着一行上一次的化学式）。
        // 0.9.3：首页 UI 优化（指标语义色、加载/错误态、日期与进度环、列表锚点与空态卡）。
        // 0.9.4：首页信息架构改为学情优先，移除已下线复习功能的待复习展示。
        // 0.9.5：复习页整块删除（路由、页面、网关、模型与测试），时钟绑定迁出。
        // 0.9.6：公式按内容宽度测量并补齐最终答案渲染；精简拍题入口，导入答案回显过程，订正后刷新闪记。
        // 0.9.7：按掌握度取材、错题改科；0.9.8：追问订正可覆写完整过程并加确认框，删右上角已掌握勾，资料库两类卡可点开完整查看。
        versionCode = 20
        versionName = "0.9.8"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        // 包体控制：首版只打 arm64-v8a（目标机型均为 64 位）。
        // 若 M8 确需 32 位，改此处并在 CHANGELOG 记录。
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        if (releaseStoreFile != null && releaseStorePassword != null &&
            releaseKeyAlias != null && releaseKeyPassword != null
        ) {
            // 签名文件不存在时立刻失败：旧写法只调用 file(...) 而不校验存在性，
            // assembleRelease 会静默产出 unsigned 包，直到 CI 的产物校验才暴露成另一条报错。
            val storeFileResolved = releaseStoreFileCandidates.firstOrNull { it.exists() }
            if (storeFileResolved == null) {
                throw GradleException(
                    "签名文件不存在。已尝试：" +
                        releaseStoreFileCandidates.joinToString("、") { it.absolutePath } +
                        "。请检查 local.properties 的 RELEASE_STORE_FILE 或 CI Secrets。",
                )
            }
            create("release") {
                storeFile = storeFileResolved
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        // 与 Kotlin 1.9.25 配套的 Compose 编译器
        kotlinCompilerExtensionVersion = "1.5.15"
    }

    packaging {
        resources {
            excludes +=
                setOf(
                    "/META-INF/{AL2.0,LGPL2.1}",
                    "/META-INF/DEPENDENCIES",
                    "/META-INF/LICENSE",
                    "/META-INF/LICENSE.txt",
                    "/META-INF/NOTICE",
                    "/META-INF/NOTICE.txt",
                    "META-INF/*.kotlin_module",
                    "DebugProbesKt.bin",
                    "kotlin-tooling-metadata.json",
                )
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    lint {
        abortOnError = true
        checkDependencies = true
        warningsAsErrors = false
        // GradleDependency / AndroidGradlePluginVersion：版本由 M1 统一锁定，不追逐最新。
        // ChromeOsAbiSupport：包体门禁要求仅 arm64，ChromeOS 不在目标机型内。
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "ChromeOsAbiSupport")
        baseline = file("lint-baseline.xml")
    }

    sourceSets {
        // Room schema 供 MigrationTest 使用
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

dependencies {
    // ---------- Compose（版本由 BOM 统一） ----------
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    // ---------- 基础、生命周期、导航 ----------
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)

    // ---------- 依赖注入 ----------
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)
    // @HiltWorker（DailyStatsWorker / RetryWorker / CacheCleanWorker / ReviewReminderWorker）
    implementation(libs.hilt.work)
    ksp(libs.hilt.ext.compiler)

    // ---------- 本地存储 ----------
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // ---------- 密钥（BYOK）与设置 ----------
    implementation(libs.androidx.security.crypto)

    // ---------- 网络与序列化 ----------
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    debugImplementation(libs.okhttp.logging.interceptor)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    // ---------- 相机与离线 OCR ----------
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    // ML Kit Text Recognition v2 **bundled** 中文变体：模型随 APK 打包，完全离线。
    // 刻意不使用 com.google.android.gms:play-services-mlkit-text-recognition*（thin 变体，
    // 需 GMS 下载模型），保证国行无 GMS 机型可用；全程不做任何图片上传。
    implementation(libs.mlkit.text.recognition.chinese)

    // ---------- 图片加载 ----------
    implementation(libs.coil.compose)

    // ---------- 后台任务与文件访问 ----------
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.documentfile)

    // ---------- 性能观测 ----------
    implementation(libs.androidx.profileinstaller)

    // ---------- 构建期 ----------
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    // ---------- 单元测试 ----------
    testImplementation(libs.junit5.api)
    testRuntimeOnly(libs.junit5.engine)
    testImplementation(libs.junit5.params)
    testImplementation(libs.turbine)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.androidx.work.testing)

    // ---------- 仪器测试 ----------
    // Room 迁移测试：MigrationTestHelper 仅在 androidTest 源集可用
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.mockk.android)
    androidTestImplementation(libs.hilt.android.testing)
    kspAndroidTest(libs.hilt.compiler)

    // ---------- 调试工具 ----------
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
