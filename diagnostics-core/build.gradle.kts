// 纯 JVM：诊断会话的边界与白名单策略（阈值、事件校验、批大小）。
// Android 侧的存储、导出与 Provider 留在 ncengine。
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
