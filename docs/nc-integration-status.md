# NC 引擎接入 Z-Flow：功能状态总结

> 截至 2026-11-17（`main` 分支）。技术细节见 [nc-window-engine.md](nc-window-engine.md)，
> 本文只回答一个问题：**哪些功能已经接入，哪些没有，为什么。**

## 0. 背景速览

Z-Flow 只有一个小窗内核：**NC 引擎**。没有内核选择器、没有总开关、没有经典虚拟屏兜底
（2026-11 精简时把虚拟屏内核、AIDL 链路和只服务于它的 system_server Hook 全部删除）。
开窗失败就是失败，不会悄悄换一条路径。

| | NC 引擎（NativeComplements） |
|---|---|
| 窗口本质 | **真实 freeform 任务**（WMS 层接管） |
| 运行位置 | system_server（窗口引擎）+ SystemUI（控件层） |
| 最近任务 | 真实任务，可配置隐藏 |
| 加载方式 | LSPosed 模块，改代码后需重载 SystemUI |

引擎与 Z-Flow 的通信通道：

1. **指令通道**：`io.relimus.zflow.COMMAND` 广播（OPEN / CONTROL / MINI），生命周期与
   行为开关（自动迷你、结束应用、贴边保活、横屏分享、隐藏最近任务）随 OPEN 下发；
2. **设置镜像通道**：引擎原生 `corner` 偏好由 Z-Flow 设置页镜像写入，改完发
   `SETTINGS_CHANGED` 广播，SystemUI 宿主重拉快照。

**外观（尺寸/迷你比例/变暗/贴边样式）不随请求下发**：引擎窗口支持长按调整大小，
几何由引擎自己的默认值决定。原本对应这些键的设置页条目（含整块「小窗外观与尺寸」）
已在本轮一并删除，避免“调了没反应”。

## 1. 已接入且真机验证通过 ✅

### 1.1 开窗入口（全部收口到 `FreeformRequestHandler` → `NcWindowBackend`）

| 入口 | 说明 |
|---|---|
| 桌面长按图标开小窗 | `popup_freeform_enable`，HookLauncher → `SOURCE_POPUP` |
| **多任务卡片上滑开小窗** | HookSwipeGesture → `SOURCE_RECENT_SWIPE`，携带被上滑卡片的 `taskId`；引擎从最近任务认领，按包名校验防任务号复用 |
| **点击通知以小窗打开** | `notify_freeform`，HookNotificationAction → `SOURCE_NOTIFICATION`；`openNotification` 保留通知的着陆 Activity；**入口受 Z-Flow 通知白名单（Room `notification_apps`）约束** |
| **底角上滑轮盘** | `radial_gesture_enable`，Launcher 手势 hook → `SOURCE_RADIAL`；从可配置的底角触发区斜向上滑，三环最多 13 个应用，松手即以小窗打开 |
| 侧边栏快捷应用 | Z-Flow 自己的悬浮侧边栏选应用后走统一链路 |
| 开放 API | `open-api_zh-Hans.md` 的两个入口（`start_freeform` 广播 / 快捷磁贴），都落到 `FreeformRequestReceiver` |

### 1.2 窗口形态与交互

| 功能 | 说明 |
|---|---|
| **出生即迷你** | 卡片上滑开的窗第一次布局就是迷你尺寸，没有「先默认窗 1 秒再缩」 |
| 迷你窗收尾 | `settleAsMini()`：失焦、重算输入窗口、恢复焦点任务；日志锚点 `MINI_SETTLED bar=0.0` |
| 无暗区 / 可触控 | 入场收尾按最终形态取 `barAlpha`（迷你=0），出生即迷你的会话不建 dim 层 |
| 单击还原 / 双击全屏 / 长按调整大小或静音 | 迷你窗三手势，引擎自带 |
| 贴边把手 = 应用图标 | 60dp 底衬 + 居中应用图标，按包名缓存；默认跟随桌面图标形状，可在「贴边」关闭恢复白色圆角底衬 |
| 关闭 = 滑到底渐隐 | 底部 15% 为关闭区，窗口渐隐缩到 35%，松手按进度过半判定 |
| 引擎安装与恢复 | 模块加载即接管后端；崩溃后 `recover()` 重挂会话 |

### 1.3 基础设施

- **LSPosed 双入口**：`ZFlowModule`（libxposed API 101，`java_init.list`）+
  `MainHook.dispatch()`（经典入口）。踩过的坑：APK 里有 `module.prop` 时 LSPosed
  忽略 `assets/xposed_init`，经典入口静默失效。排查：`adb logcat -s ZFlowMini`。

### 1.4 底角上滑轮盘（从 `feat/radial-gesture` 合回）

NC 的角落扇形菜单已删，斜滑菜单由 Z-Flow 自己的轮盘承担：

| 环节 | 实现 |
|---|---|
| 触发 | Launcher 的 `TouchInteractionHandler.onInputEvent` 里起手落在触发区内（默认右下角 20%×12%，可镜像到左侧）→ 斜向上滑越过 slop 才展开 |
| 展开 | 独立 overlay 窗口（type 2006），背景真高斯模糊 + 圆心径向渐变；三环 3+4+6 最多 13 格 |
| 抢占 | 确认是上滑后调 `InputMonitorCompat.pilferPointers()`，桌面不再跟着手势翻页 |
| 名单 | `RadialAppsStore`（有序 `pkg|userId`）→ 空则退回侧边栏应用 → 再空取最近任务前 6 个 |
| 提交 | 松手取「真的选过」的格子 → `StartFreeformReceiver(source=radial)` → `FreeformRequestHandler` → NC 引擎开窗 |
| 安全 | 看门狗（未展开 2s / 已展开 6s 无事件）清场；只挂单参数 `InputEvent` 的精确方法，`InputEventReceiver` 家族禁挂 |

设置项在「启动与触发 → 桌面与手势」：上滑轮盘开关（默认开启）、触发区域（四滑杆 + 镜像）、
轮盘应用（勾选顺序即排列顺序）。开关缺省值必须同时改 `settings.xml` 与
`NotificationSettingsProvider.FEATURE_FLAG_DEFAULTS`，否则设置页显示与 Launcher 读到的值会打架。

真机验证（2026-11-17）：`reveal ok corner=BOTTOM_RIGHT count=6 rings=2 shares=[2,4]`，
选 Telegram 后任务为 `mode=freeform`，小窗正常浮在桌面上。

## 2. 已接入、待真机复验 🧪

代码完成、编译安装通过（**改引擎代码后要重载 SystemUI 才生效**）：

| 功能 | 验证点 |
|---|---|
| **多迷你窗并存** | 连开多个小窗同时挂着（`pinned` 列表），向下堆叠错开（`MINI_CASCADE`）；数量上限为引擎默认 2 |
| 贴边图标 / 滑底渐隐 | 贴边是应用图标；拖到底渐隐、无叉号 |
| 原生设置镜像 7 项 | `nc_*` 开关改完广播给 SystemUI 立即重拉 |
| **扇区删除后的引擎** | 引擎侧不再有角落斜滑；斜滑由 Z-Flow 轮盘接管（见 1.4），小窗控制条、迷你窗、贴边、通知开窗正常 |

## 3. 已接入的设置项

### 3.1 引擎原生设置 → `corner` 镜像 + `SETTINGS_CHANGED` 广播

| 设置页键 | 引擎键 | 默认 | 作用 |
|---|---|---|---|
| `nc_auto_minimize` | `autoMinimizeOnOpen` | 开 | 开新窗时上一个默认窗收成迷你（否则直接关闭） |
| `nc_end_on_close` | `endOnClose` | 关 | 关掉应用的最后一个窗口时 force-stop 该应用 |
| `nc_keep_edge_awake` | `keepEdgeAwake` | 关 | 贴边迷你窗保活应用进程 |
| `nc_double_close` | `doubleClose` | 关 | 双击空白处才关闭（默认单击） |
| `nc_hide_window_recents` | `hideRecents` | 关 | 小窗任务不进最近任务（与「隐藏 Z-Flow 自己」是两回事） |
| `nc_landscape_share_window` | `landscapeShareWindow` | 开 | 实际分享（SEND / SEND_MULTIPLE）目标以窗口打开，不接管普通链接 |

小窗黑名单（Room）由 Z-Flow 侧 `isBlacklistedOrBlock()` 拦在开窗前。

### 3.2 外观类设置：贴边把手形状同步与露出比例

| 键 | 状态 |
|---|---|
| `nc_dock_icon_shape`（贴边图标跟随桌面形状） | **保留并已接通**：镜像到 `corner.dockIconShape`；开启时 `EdgeIcon` 使用桌面蒙版，关闭恢复白色圆角底衬 |
| `freeform_dock_style`（贴边把手露出比例，28%~100%） | **保留并已接通**：镜像到 `corner.dockStyle`，`WindowControls` 按比例决定把手露出多宽、窗口宽度同步收缩 |
| `freeform_size` / `freeform_size_land` / `freeform_float_view_size` | 已删除（引擎不消费，长按即可调整大小） |
| `freeform_dimming_amount` | 已删除（dim 固定 20%） |
| `freeform_scale`（DPI） | 已删除（引擎接管真实 task，DPI 由系统决定） |
| `manual_adjust_freeform_rotation` | 已删除（引擎没有“手动调整”入口） |
| `ime_double_tap_retrigger` | 已删除（NC 没有底栏，IME 交给系统） |
| `max_freeform_windows` / `window_engine` | 已删除（引擎固定 2 窗、固定走 NC） |

整块「小窗外观与尺寸」页面已撤掉，`freeform_dock_style` 挪到「运行规则与交互 → 贴边」。
删掉的键在代码里以默认值兜底，不再有第二套内核去读它们。

横屏应用名单（`landscape_apps`）保留：它决定“哪些应用以横屏小窗打开”，仍有意义。

## 4. 本轮精简：已删除的 NC 功能 ❌

用户决定「只保留 NC 小窗引擎，删除与 Z-Flow 高度拟合的部分」：

| 删除项 | 理由 |
|---|---|
| **角落扇形菜单全套**（FanView/HotspotView/CornerGesture/快捷操作面板） | 斜向滑动呼出的应用扇区与 Z-Flow 自己的轮盘高度拟合（轮盘来自 `feat/radial-gesture`，已合回 `main`）；连同扇区专属的快捷操作（Wi-Fi/免打扰/截屏/录屏/亮度/音量/媒体控制，`WindowQuickHost` + `QuickActionCatalog`）、热区参数（`Config` 里 heat/distance/radius/icon/fanCount 等 10 项）、`LauncherGuard`（Pixel Launcher hook）一并移除 |
| **外观设置 8 项接入**（`WindowSettings` Bundle 通道、`SETTINGS` 指令、`dockStyle`/`maxWindows` extra），以及设置页里对应的 8 个条目 | 引擎已有长按调整大小；尺寸/比例/变暗/贴边样式交回引擎默认值，设置项留着也是假开关 |
| **通知点击接管**（`NotificationWindow`，从未安装的死代码） | Z-Flow 自己的通知钩子（带白名单）已覆盖 |
| **录屏 QS 磁贴适配**（`WindowTools`） | 只服务于扇区的「录屏」快捷操作 |
| **长按返回手势死代码**（`LongBackGesture`/`BackSwipe`/`BackHandoffState`） | 引擎内零引用（上游管理器侧功能） |
| **演示/诊断 Activity**（`DemoActivity`/`DiagnosticActivity`/`TaskTools`） | 无 manifest 声明的死代码 |
| **黑名单 → `corner.blocked` 镜像** | `blocked` 只被扇区消费，扇区已删 |

保留与 Z-Flow 互补的引擎内部能力：`LinkedBack`（小窗根返回路由）、
`ShareWindow`（分享开小窗）、`ServerViewport`（freeform 任务
viewport 一致性）、`WindowContinuation`（贴边保活）。

**「双击底部中心唤出键盘」**：当前代码里不存在（上游的 `ime_double_tap_retrigger`
参数与经典内核兜底实现已在开窗签名精简时一并删除），无需删除。

## 4.1 死代码清理（移植残留，2026-11）

引擎是整包移植来的，保留了上游的双产品变体与伴随功能骨架。逐类核对引用后，
下面这些全仓库零引用，已删除且不改变任何在用行为：

| 删除项 | 上游用途 / 为什么在这里是死的 |
|---|---|
| `java_init.list` 的 `LauncherGuard` 条目 | 桌面防误触模块没移植，类不存在，LSPosed 每次开机抛一次 `ClassNotFoundException` |
| `core/HostSnapshot` | 宿主配置快照；实际 `SystemUiHost` 直接走 `ConfigProvider`，这条兜底从没接上 |
| `core/ui/MenuBackground` | 菜单圆角背景模糊；菜单由 `WindowControls` 直接画纯色 |
| `core/WindowBackendSelection` | 用 PM 组件状态记「完整版 / 仅小窗版」；Z-Flow 固定走 NC |
| `WindowShortcutActivity` | 往桌面加「当前窗口」快捷方式，不在任何清单里 |
| `WindowHostPolicy` | 角落 / 默认槽位 / 通知入口的准入判断，唯一的调用方 `dropAvailable` 也是零引用 |
| `Rules.triggered` / `fanSelection` / `validPackage` | 底角扇形菜单的角度判定，判定已由 Z-Flow 轮盘承担 |
| `BackVisual` + `PREPARE_BACK` / `CANCEL_BACK` / `FINISH_BACK` 通道 | 返回动画预览接力：发送端没有任何调用方，接收端却注册着监听，引擎里 5 个方法等不到请求 |
| `HostExtras` / `ProductFeatures` | 弹幕通知、旋转建议、边缘防误触、受保护区域上报，12 个方法全是空实现，`SystemUiHost` 却每帧拼 JSON 喂它们 |
| `OTP_INPUT` / `Wire.inputDigits` | 验证码自动填写：`createInput()` 恒返回 null，分支只会回失败码 |
| `MOVE` / `RELEASE` 指令 | 拖迷你窗本体自由移动，控件层只发 `MINI_DRAG` |
| 19 张 `ic_game_*`、5 张 `ic_qs_*`、`ic_shortcut_window` | 游戏助手面板 / 快捷设置磁贴 / 快捷方式图标，引用数全为 0 |

`maxWindows` 注释写着「由打开请求携带」，但没有任何请求带这个值
（`max_freeform_windows` 设置项已删），实际恒为 2；改成显式常量 `MINI_WINDOW_LIMIT`。

### 4.2 取消「双内核 / 双产品」全部残留（2026-11）

这两项本来被列为「产品决定，先保留」，最终按「把它当成一个新项目、不留回退」处理：

| 删除项 | 说明 |
|---|---|
| **NC 引擎总开关**（`nc_engine_enabled` / `Config.enabled()` / `Engine.enabled/setEnabled`） | 关掉它唯一的用途是回退经典内核；内核没了，开关只剩「关掉后什么都不发生」。设置页条目、`corner.enabled` 迁移逻辑、`SystemUiHost` 三处 `enabled()` 判断、`Wire` 两处 `&&` 一并删除 |
| **`core/WindowBackendEligibility`** + Manifest 的 BOOT_COMPLETED / MY_PACKAGE_REPLACED receiver | 只是把总开关投影成 PM 组件状态给 system_server 读，开关删了它就没有输入 |
| **双产品仲裁**（`ModuleIdentity` / `WindowBackendOwnership` / `WindowBackendConflict`） | 只在同时装了上游 NativeComplements 时才生效；Z-Flow 是唯一产品，`SunWindowModule` 直接建引擎，不再比对归属 |
| **经典虚拟屏内核**（`FreeformWindow` / `FreeformManager` / `ImeRetrigger` / `FreeformConfig` / `IFreeformManager.aidl` / `FreeformManagerProxy` / `ServiceProvider` / `UserService` / `FreeformService`） | 约 5000 行。`FreeformRequestHandler` 现在只有 `NcWindowBackend` 一条出口，失败即返回 false |
| **虚拟屏专用 system_server Hook**（`HookFramework` / `HookImeInsetsBridge` / `HookImeAdjustResize` / `HookReload` / `HookPredictiveBack` / `HookSystemUI` / `HookSystem`） | 全部以 `isManagedDisplay()`（虚拟屏）为前提，虚拟屏不存在时是空转；`MainHook` 不再向 `android` 进程分发任何 Hook |
| **应用侧“服务是否连上”状态**（`ZFlow.isRunning` / `recheckConnection`、首页与权限页的 Shizuku 状态卡、`ServiceProvider`） | system_server binder 不再存在，这张卡永远显示未连接 |

## 5. 未实现——可以做到，但本阶段没做 ⏸

| 功能 | 原因 / 备注 |
|---|---|
| 尺寸类设置的就地重排 | 已打开的窗口不跟随设置变化；如需支持要引擎加「按新几何重算当前会话」的遍历 |
| 引擎安装失败的自动回退 | `SunWindowModule` 预检不过时只是不建引擎，开窗请求会失败并记日志；没有第二套内核可退 |
| 数量上限的设置接入 | 引擎固定 2 个（`MINI_WINDOW_LIMIT`），`max_freeform_windows` 设置项已删除 |
| `manual_adjust_freeform_rotation` | 引擎有旋转门控（`RotationGate`）但没有「手动调整」入口，设置项已删除 |

## 6. 不能实现——引擎架构层面无对应能力 ❌

| Z-Flow 设置 | 为什么做不到 |
|---|---|
| `freeform_scale`（DPI 缩放） | 引擎接管的是真实 task，DPI 由系统配置决定；旧实现自己也不生效 |
| `ime_double_tap_retrigger` | 旧实现底栏的 IME 方案，NC 引擎没有底栏，IME 完全交给系统；设置项已删除 |

**与内核无关、不适用搬运的**：`hide_from_recent`（隐藏的是
Z-Flow 自己）、`popup_bubble_block`（通知气泡拦截）、`trusted_callers`、保活
`service_type`、悬浮侧边栏本身（只有「选完应用开窗」这一步落到内核）。

## 7. 已知问题与风险

1. **每秒约 1.3 次 STATUS 心跳**：源码复核确认来自 `SystemUiHost.poll` 的 750ms 定时查询，用于
   前台任务、IME 和系统遮挡信息；熄屏停止、亮屏恢复，不是仅凭频率就能认定的卡死恢复循环。
   本次保留该原生适配需要的轮询，未量测设备功耗。
2. **多迷你窗的焦点与输入分发**：槽位、上限、生命周期和恢复判定已进入 JVM 核心并有测试；
   `finishGroup` / `occupySlot` / `presentExisting` 的实际 WM 焦点与输入事务仍需真机回归。
   若出现「展开 A 时 B 变黑/点不动」，抓 `adb logcat -s SunWindowDemo5 ZFlowMini`。
3. **镜像默认值约束已统一来源**：`WindowEngineSettings`、`HostSettings` 与 `Config` 共用
   `contracts.EngineKeys` 的 7 个布尔和 1 个整数定义，并由契约/引擎测试核对。增加设置时继续只改这一来源。
4. **广播定向**：`SETTINGS_CHANGED` 必须 `setPackage("com.android.systemui")`，
   接收方还按发送方 UID 校验是本应用。改这条链路时两边都要过。

## 8. 排查速查

```
adb logcat -s ZFlowMini SunWindowDemo5 NativeComplements

ZFlowMini      hook ready classes=3       ← LSPosed 双入口正常
ZFlowMini      open pkg=… task=… mini=…   ← Z-Flow 侧请求已发出
SunWindowDemo5 MINI_SETTLED task=… bar=0.0 ← 迷你收尾正常（bar 必须是 0.0）
SunWindowDemo5 MINI_CASCADE               ← 多个迷你窗已错开位置
```

一条 ZFlowMini 日志都没有 → 九成是 `java_init.list` 入口没起来，重载 SystemUI；
有 `open` 没有 `MINI_SETTLED` → 引擎侧收尾问题，看 SunWindowDemo5 的拒绝行。
