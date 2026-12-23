// NativeComplements 小窗引擎移植模块。
//
// 该模块把上游 NativeComplements 的小窗内核（WindowEngine / SystemUiHost /
// WindowControls / Wire / Config 等）以 library 形式并入 Z-Flow：
//  - 保留上游包名 dev.local.sunwindowdemo 与资源命名空间，避免大规模重命名；
//  - 由 Z-Flow 侧负责入口（侧边栏、磁贴、通知、桌面长按）与设置界面；
//  - Hook 框架保持上游的 libxposed API 101，与 Z-Flow 原有的经典 Xposed 入口并存。
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.local.sunwindowdemo"
    compileSdk = 36

    defaultConfig {
        minSdk = 33
        // 上游用 BuildConfig.APPLICATION_ID 拼 authority/广播 action，
        // library 没有 applicationId，这里显式给出宿主包名。
        buildConfigField("String", "MODULE_PACKAGE", "\"io.relimus.zflow\"")
        buildConfigField("String", "MODULE_VERSION_NAME", "\"" + (providers.gradleProperty("zflowVersionName").orNull ?: "1.0.1") + "\"")
        buildConfigField("int", "MODULE_VERSION_CODE", (providers.gradleProperty("zflowVersionCode").orNull ?: "1"))
        // 引擎大量使用反射/字符串查找，混淆规则随库合并到宿主
        consumerProguardFiles("consumer-rules.pro")
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
        }
    }

    compileOptions {
        // 真机构建用 Java 21（AGP 9 要求）；只有 JDK 17 的沙盒可传 -Pzflow.jdk17=true 降级验证。
        val jdk17 = providers.gradleProperty("zflow.jdk17").orNull == "true"
        sourceCompatibility = if (jdk17) JavaVersion.VERSION_17 else JavaVersion.VERSION_21
        targetCompatibility = if (jdk17) JavaVersion.VERSION_17 else JavaVersion.VERSION_21
    }
}

dependencies {
    // 悬浮菜单列表需要 NestedScrollingChild 兼容实现。
    implementation(libs.androidx.core.ktx)
    // libxposed API 101 由 LSPosed 在运行时注入，仅编译期可见。
    compileOnly(files("libs/libxposed-api-101.0.1.jar"))
    // system_server 内部类（SurfaceControl/WindowState 等）的编译桩，不打包。
    compileOnly(files("libs/hidden-stubs.jar"))
    // 小窗规则的值部分：几何、准入、呈现、生命周期、恢复判定（纯 JVM，无 Android 依赖）
    implementation(project(":window-core"))
    // 开窗请求/结果的契约类型（OpenResult / LaunchRequest / WindowBackend）
    implementation(project(":contracts"))
    // 小窗静音的需求/状态判定（audio-core，可 JVM 测试）
    implementation(project(":audio-core"))
    // 诊断会话的边界与白名单（diagnostics-core，可 JVM 测试）
    implementation(project(":diagnostics-core"))
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation(files("libs/libxposed-api-101.0.1.jar"))
}
