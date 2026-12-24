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

// keystore 文件存在且密码齐全才启用签名；本地无凭据时 release 产未签名 APK（仍可编译），CI 由 requireSigning 拦截
val signingStoreFileResolved = signingStoreFilePath?.let { rootProject.file(it) }
val hasSigningCreds = signingStoreFileResolved != null &&
    signingStoreFileResolved.exists() &&
    !signingStorePassword.isNullOrEmpty() &&
    !signingKeyPassword.isNullOrEmpty() &&
    !signingKeyAlias.isNullOrEmpty()

// Release CI 传 -Pzflow.requireSigning=true：签名凭据不全直接失败，
// 不允许悄悄产出未签名 APK 还让流水线变绿。本地构建不传此参数，行为不变。
if (providers.gradleProperty("zflow.requireSigning").orNull == "true" && !hasSigningCreds) {
    throw GradleException("zflow.requireSigning=true 但签名凭据不全（storeFile/storePassword/keyPassword/keyAlias），拒绝产出未签名 release APK")
}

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

// Kotlin jvmTarget 必须与上面的 compileOptions 一致（同受 -Pzflow.jdk17 开关控制），
// 否则 Kotlin/Java 字节码目标不一致，KGP 会报错或产出混合 class 版本。
// 纯 JVM 模块（gesture-core 等）保持 17：它们被 D8 消费，且 JDK 17 沙盒要能编译。
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    val jdk17 = providers.gradleProperty("zflow.jdk17").orNull == "true"
    compilerOptions {
        jvmTarget.set(
            if (jdk17) org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
            else org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21
        )
    }
}

// 全局排除上游 androidx.appcompat：代码里的 androidx.appcompat.* 类
// （AppCompatActivity/SwitchCompat 等）由 rikkax-appcompat 这个 fork 提供
// （dev.rikka.rikkax.appcompat:appcompat，包名仍是 androidx.appcompat）。
// material 与 preference-ktx 会传递依赖上游 appcompat，不排除就会与 fork
// 重复类、dex 失败。此排除不能删，除非同时去掉 rikkax-appcompat 改回上游。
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

    // Xposed 三套 API 并存是双入口设计的必需（见 MainHook 类注释）：
    // 经典入口 assets/xposed_init 走 de.robv 82（compileOnly，运行时 LSPosed 注入，
    // 与 manifest 的 xposedminversion=82 对应）；新入口 ZFlowModule 走 libxposed 101
    // （ncengine 的 module.prop minApiVersion=101）。两条都不能删。
    compileOnly(libs.xposed.api)
    // libxposed API 101：新入口（ZFlowModule）需要实现 XposedModule。
    // 与 ncengine 共用同一份 jar，运行时由 LSPosed 注入，不打包。
    compileOnly(files("../ncengine/libs/libxposed-api-101.0.1.jar"))
    // EzXHelper 必须 implementation 打包：EzXposed.initZygote/initHandleLoadPackage
    // 与 finder/util 在被 hook 的进程里运行时执行，宿主进程没有这份类。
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
    implementation(project(":foundation"))

    // 纯 JVM 安全策略：UID 信任、能力令牌、请求准入闸门
    implementation(project(":zflow-core"))
}

// 部署约定：Android 适配留在 app/ncengine；有限公开规则 API 与所有者由同一个检查器维护。
val verifyFeatureBoundaries by tasks.registering(Exec::class) {
    group = "verification"
    description = "检查生产源码、Gradle DAG、适配边界与协议入口"
    workingDir(rootProject.projectDir)
    commandLine("python3", rootProject.file("tests/verify_architecture.py").absolutePath)
    doLast {
        // implementation 必须隐藏引擎规则；检查实际变体，防止 api 或间接依赖泄漏。
        val expected = setOf(":ncengine", ":contracts", ":foundation", ":gesture-core", ":zflow-core")
        listOf("debugCompileClasspath", "releaseCompileClasspath").forEach { name ->
            val visible = configurations.getByName(name).incoming.resolutionResult.allComponents
                .mapNotNull { (it.id as? org.gradle.api.artifacts.component.ProjectComponentIdentifier)?.projectPath }
                .toSet() - ":app"
            if (visible != expected) {
                throw GradleException("$name project boundary changed: expected $expected, got $visible")
            }
        }
        logger.lifecycle("verifyFeatureBoundaries OK (source owners and app compile classpaths)")
    }
}
