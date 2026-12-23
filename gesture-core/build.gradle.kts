// 纯 Kotlin/JVM：轮盘几何、布局预算、动画曲线与手势门控。
// 不依赖 Android、不依赖 app 进程；任何规则修改都必须能在 JVM 单测里验证。
plugins {
    kotlin("jvm")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
}
