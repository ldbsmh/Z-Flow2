// 纯 JVM：Z-Flow 的安全策略与请求准入（UID 信任、能力令牌、去重闸门、调用方白名单解析）。
// 与 Android 无关；app 的 Provider/Receiver/hook 依赖本库，不再各自判一遍。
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
