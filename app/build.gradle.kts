import com.android.build.api.dsl.ApplicationExtension
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
    alias(libs.plugins.refine)
}

// ===== 签名配置 =====
// 本地构建：读取根目录 keystore.properties（含密码，已在 .gitignore 中，不入库）。
// CI 构建：keystore 由 SIGNING_KEYSTORE_BASE64 Secret 解码到 SIGNING_STORE_FILE，
//          密码/alias 由 SIGNING_STORE_PASSWORD / SIGNING_KEY_PASSWORD / SIGNING_KEY_ALIAS 注入。
// keystore 文件本身不入库，避免仓库泄露即密钥泄露。
val signingProperties = Properties()
val keystorePropertiesFile = rootProject.file("keystore.properties")
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.inputStream().use { signingProperties.load(it) }
}

val signingStoreFilePath = System.getenv("SIGNING_STORE_FILE")
    ?: signingProperties.getProperty("storeFile")
val signingStorePassword = System.getenv("SIGNING_STORE_PASSWORD")
    ?: signingProperties.getProperty("storePassword")
val signingKeyPassword = System.getenv("SIGNING_KEY_PASSWORD")
    ?: signingProperties.getProperty("keyPassword")
val signingKeyAlias = System.getenv("SIGNING_KEY_ALIAS")
    ?: signingProperties.getProperty("keyAlias")

// keystore 文件存在且密码齐全才启用签名；否则 release 产未签名 APK（仍可正常编译）
val signingStoreFileResolved = signingStoreFilePath?.let { rootProject.file(it) }
val hasSigningCreds = signingStoreFileResolved != null &&
    signingStoreFileResolved.exists() &&
    !signingStorePassword.isNullOrEmpty() &&
    !signingKeyPassword.isNullOrEmpty() &&
    !signingKeyAlias.isNullOrEmpty()

extensions.configure<ApplicationExtension> {
    namespace = "io.relimus.zflow"
    compileSdk = 36

    if (hasSigningCreds) {
        signingConfigs {
            create("release") {
                storeFile = signingStoreFileResolved
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    defaultConfig {
        applicationId = "io.relimus.zflow"
        minSdk = 33
        targetSdk = 36
        // CI 通过 -PzflowVersionCode / -PzflowVersionName 注入构建序号；
        // 本地构建（未传参）时使用下面的默认值。
        versionCode = (providers.gradleProperty("zflowVersionCode").orNull ?: "1").toInt()
        versionName = providers.gradleProperty("zflowVersionName").orNull ?: "1.0.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isShrinkResources = true
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 密码齐全时用 release 签名；否则产未签名 APK
            if (hasSigningCreds) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        // 真机构建用 Java 21（AGP 9 要求）；只有 JDK 17 的沙盒可传 -Pzflow.jdk17=true 降级验证。
        val jdk17 = providers.gradleProperty("zflow.jdk17").orNull == "true"
        sourceCompatibility = if (jdk17) JavaVersion.VERSION_17 else JavaVersion.VERSION_21
        targetCompatibility = if (jdk17) JavaVersion.VERSION_17 else JavaVersion.VERSION_21
    }

    buildFeatures {
        buildConfig = true
        viewBinding = true
    }
}

configurations.all {
    exclude(group = "androidx.appcompat", module = "appcompat")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)

    compileOnly(libs.xposed.api)
    // libxposed API 101：新入口（ZFlowModule）需要实现 XposedModule。
    // 与 ncengine 共用同一份 jar，运行时由 LSPosed 注入，不打包。
    compileOnly(files("../ncengine/libs/libxposed-api-101.0.1.jar"))
    implementation(libs.ezxhelper.core)
    implementation(libs.ezxhelper.api)

    implementation(libs.rikkax.appcompat)
    implementation(libs.rikkax.borderview)
    implementation(libs.rikkax.recyclerview.ktx)

    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.room.ktx)

    implementation(libs.androidx.preference.ktx)
    implementation(libs.rikkax.preference.simplemenu)

    implementation(libs.tinypinyin)

    implementation(libs.lottie)

    implementation(libs.glide)

    implementation(libs.hiddenapibypass)

    implementation(libs.rikkax.refine.runtime)

    // NativeComplements 小窗内核（libxposed API 101 入口随库一起打包）
    implementation(project(":ncengine"))

    // 纯 JVM 规则库：轮盘几何/布局/动画/手势门控（无 Android 依赖，可独立单测）
    implementation(project(":gesture-core"))

    // 跨功能契约：LaunchRequest / OpenResult / WindowBackend / BackendSettings
    implementation(project(":contracts"))

    // 纯 JVM 安全策略：UID 信任、能力令牌、请求准入闸门
    implementation(project(":zflow-core"))
}

// 阶段 8 的架构边界检查：
// app 源码不得引用 ncengine 的 rules 内部包（dev.local.sunwindowdemo.features.*），
// 也不得直接引用 window-core / audio-core / diagnostics-core 的 core 实现——
// 这些只能由 runtime/ncengine 适配器消费，app 只看 contracts 与各库的对外门面。
// （zflow-core 是 app 自己的纯策略库，允许直接引用。）
val verifyFeatureBoundaries by tasks.registering {
    group = "verification"
    description = "检查 app 源码是否越过 feature-ports 边界"
    // 只禁「实现包」：gesture.radial / zflow.core 是 app 的对外门面（RadialGeometry 等仍可被视图调用）。
    val forbidden = listOf("dev.local.sunwindowdemo.features", "io.relimus.zflow.audio.core",
        "dev.local.sunwindowdemo.Geometry", "dev.local.sunwindowdemo.WindowControl",
        "dev.local.sunwindowdemo.WindowPolicy", "dev.local.sunwindowdemo.WindowPresentation",
        "dev.local.sunwindowdemo.WindowAdmission", "dev.local.sunwindowdemo.WindowLifecycle",
        "dev.local.sunwindowdemo.WindowRecoveryPolicy", "dev.local.sunwindowdemo.WindowHistory",
        "dev.local.sunwindowdemo.WindowNavigation", "dev.local.sunwindowdemo.LaunchCoverFlow",
        "dev.local.sunwindowdemo.MiniMagnet", "dev.local.sunwindowdemo.MotionStyle",
        "dev.local.sunwindowdemo.OpenWaitState", "dev.local.sunwindowdemo.RotationGate",
        "dev.local.sunwindowdemo.GestureGate", "dev.local.sunwindowdemo.GestureMath",
        "dev.local.sunwindowdemo.StateTransition")
    val srcDir = layout.projectDirectory.dir("src/main/java")
    doLast {
        var bad = 0
        srcDir.asFile.walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }.forEach { f ->
            val text = f.readText()
            forbidden.forEach { token ->
                if (text.contains(token)) {
                    logger.error("forbidden reference '$token' in ${f.relativeTo(srcDir.asFile)}")
                    bad++
                }
            }
        }
        if (bad > 0) throw GradleException("feature boundary violations: $bad")
        logger.lifecycle("verifyFeatureBoundaries OK")
    }
}
