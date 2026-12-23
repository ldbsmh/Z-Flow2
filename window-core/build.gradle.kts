// 纯 JVM：小窗规则的值部分（几何、准入、呈现、生命周期、恢复判定）。
// 不依赖 Android；Android 适配与 WM 事务留在 ncengine。
plugins {
    java
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test { useJUnit() }
