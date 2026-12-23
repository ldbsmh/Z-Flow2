pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://maven.aliyun.com/repository/public")
        maven { url = uri("https://api.xposed.info") }
        maven { url = uri("https://jitpack.io") }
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
