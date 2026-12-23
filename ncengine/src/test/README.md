# ncengine JVM 测试

本目录的 `EngineResultTest` 在**普通 JVM** 上验证 `Engine` 的开窗结果语义，
不依赖 AGP 的 `testDebugUnitTest`（那条路需要 android.jar 与 Android 运行时桩）。

`stubs/` 里是最小 Android 桩，仅够编译 `Engine` / `HostSettings`：

```bash
# 1. 编桩
javac -d /tmp/stubs $(find ncengine/src/test/stubs -name '*.java')
# 2. 编 Engine（需要 window-core、contracts 与 compileOnly 桩）
# 3. javac EngineResultTest.java 然后 JUnitCore dev.local.sunwindowdemo.EngineResultTest
```

正式环境若希望纳入 Gradle，可给 `:ncengine` 加一个带 `stubs` 的 JVM Test 任务。
