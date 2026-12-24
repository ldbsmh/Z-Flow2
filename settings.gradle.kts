// 仓库内容过滤（content filtering）：每个仓库只允许提供它真正托管的 group，
// 防止某个仓库被投毒/劫持时冒充其他来源的坐标（依赖混淆）。
// 过滤规则按各模块实际依赖 group 编写（见 gradle/libs.versions.toml 与各模块
// build.gradle.kts）：
//  - androidx.* / com.android.* / com.google.android.* 只在 Google Maven；
//  - de.robv.android.xposed 只在 api.xposed.info；
//  - com.github.bumptech.glide 虽是 com.github.* 前缀，但官方发布在
//    Maven Central，所以 mavenCentral 不能排除 com.github.*，jitpack 只能
//    排在 mavenCentral 之后作兜底，否则会把 glide 劫持到 jitpack 的
//    GitHub 构建产物（版本命名与产物来源都不同）；
//  - com.github.promeg:tinypinyin 不在 Maven Central（实测 404），只在
//    阿里云 public（jcenter 聚合）有，所以阿里云必须放行这一个 group；
//  - 阿里云 public 排最后且排除上面所有专属坐标，只作 Central 不可达时
//    的兜底（国内构建速度靠它，但不让它冒充官方源）。
pluginManagement {
    repositories {
        // AGP 插件 marker（com.android.application/library）与 AGP 本体只在 Google Maven
        google {
            content {
                includeGroupByRegex("androidx\\..*")
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("com\\.google\\.android(\\..*)?")
            }
        }
        // Kotlin / KSP 插件 marker；其传递依赖由 Portal 代理 Central，
        // 过滤它容易误伤插件的传递依赖，故不加过滤
        gradlePluginPortal()
        // refine 插件（dev.rikka.*）、kotlin-gradle-plugin（org.jetbrains.kotlin）
        // 及 buildscript classpath 的传递依赖都在 Central；
        // 排除 Google 专属 group，避免 Central 冒充 AGP/AndroidX 坐标。
        // 原来的 jitpack 已移除：没有任何插件或插件传递依赖来自 jitpack。
        mavenCentral {
            content {
                excludeGroupByRegex("androidx\\..*")
                excludeGroupByRegex("com\\.android(\\..*)?")
                excludeGroupByRegex("com\\.google\\.android(\\..*)?")
                excludeGroup("de.robv.android.xposed")
            }
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("androidx\\..*")
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("com\\.google\\.android(\\..*)?")
            }
        }
        // 经典 Xposed API 82 的唯一官方源，只允许它自己的 group
        maven {
            url = uri("https://api.xposed.info")
            content {
                includeGroup("de.robv.android.xposed")
            }
        }
        mavenCentral {
            content {
                excludeGroupByRegex("androidx\\..*")
                excludeGroupByRegex("com\\.android(\\..*)?")
                excludeGroupByRegex("com\\.google\\.android(\\..*)?")
                excludeGroup("de.robv.android.xposed")
                // 注意：不排除 com.github.* —— glide 官方就在 Central
            }
        }
        // 当前没有依赖真正来自 jitpack；保留作 com.github.* 的兜底，
        // 排在 Central 之后确保 glide 优先走官方 Central 产物；
        // tinypinyin 在 jitpack 没有对应坐标，排除以免无谓请求
        maven {
            url = uri("https://jitpack.io")
            content {
                includeGroupByRegex("com\\.github\\..*")
                excludeGroup("com.github.promeg")
            }
        }
        // 阿里云 public 镜像：只镜像 Central 的普通 group，
        // 排除 Google/Xposed/jitpack 专属坐标（public 聚合了 jcenter，
        // 历史上 de.robv.android.xposed 就在 jcenter，不能让镜像冒充官方源）
        maven("https://maven.aliyun.com/repository/public") {
            content {
                excludeGroupByRegex("androidx\\..*")
                excludeGroupByRegex("com\\.android(\\..*)?")
                excludeGroupByRegex("com\\.google\\.android(\\..*)?")
                // com.github.* 中只放行 tinypinyin 的 com.github.promeg
                excludeGroupByRegex("com\\.github\\.(?!promeg$).*")
                excludeGroup("de.robv.android.xposed")
                excludeGroup("io.github.libxposed")
            }
        }
    }
}

rootProject.name = "Z-Flow2"
include(":app")
include(":ncengine")
include(":gesture-core")
include(":foundation")
include(":window-core")
include(":contracts")
include(":audio-core")
include(":zflow-core")
include(":diagnostics-core")
