// 与产品无关的 JVM 生命周期机制：取消、代次、订阅、读取合并。
// 不依赖 Android、不依赖任何领域概念。
plugins {
    kotlin("jvm")
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test { useJUnit() }
