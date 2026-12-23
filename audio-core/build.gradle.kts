// 纯 JVM：小窗静音的「需求 × 状态」判定（哪些播放器该被压、哪些该恢复、何时注销监听）。
// 不依赖 Android；真正的 VolumeShaper 写入与 AudioManager 反射留在 ncengine 的 WindowAudio。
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
