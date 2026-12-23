// 跨功能的有限领域值与端口：开窗请求/结果、后端端口、设置读写端口。
// 不依赖 Android 与 ncengine；实现类（ncengine 适配、app 组合根）各自提供。
plugins {
    java
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":foundation"))
    testImplementation(libs.junit)
}

tasks.test { useJUnit() }
