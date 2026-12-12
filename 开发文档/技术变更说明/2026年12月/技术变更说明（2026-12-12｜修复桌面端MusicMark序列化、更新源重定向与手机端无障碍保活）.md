## 2026-12-12｜修复桌面端 MusicMark 序列化、更新源重定向与手机端无障碍保活 (TechChangeSpec_2026-12-12-MusicMark-Serializer-And-Accessibility-KeepAlive)

### 方案总览与实现要点

本次更新在特性分支 `feat/musicmark-exclude-limusic` 上完成三项核心修复与增强，并将版本号由 `448` 提升至 `449`（`4.49` / `4.49 GH`）：

1. **修复桌面端（GraalVM Native Image）MusicMark POST 序列化崩溃并彻底消除反射依赖**：
   - 将 [MusicMarkDataClasses.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMarkDataClasses.kt) 中的 `MusicMarkAuthConfig.encode` / `decode` 改为显式传入编译期生成的 `serializer()`。
   - 将 [MusicMarkApiClient.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMarkApiClient.kt) 的 `POST /api/listens` 与 `POST /api/listens/batch` 请求体统一经由 `setStaticJsonBody(serializer, payload)` 在编译期静态编码为 JSON 字符串后发送，并将所有响应解码 `decodeBody` 改为显式接收 `DeserializationStrategy<T>`，彻底绕开 Ktor `ContentNegotiation` 的运行时反射查找。
   - 由于协议层已完全零反射收发 JSON，同步简化 [MusicMark.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMark.kt) 中的 `MusicMarkTransport`，直接复用 `Requesters.baseKtorClient` / `baseKtorTrustAllClient`，移除多余的 `ContentNegotiation` 包装客户端与互斥缓存开销。
   - 在 [MusicMarkTest.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonTest/kotlin/com/arn/scrobble/api/musicmark/MusicMarkTest.kt) 中刻意移除 `ContentNegotiation` 插件，直接以裸 `MockEngine` 验证静态序列化与 `application/json` 请求头。

2. **修复桌面端自动更新误拉取上游原版安装包的问题**：
   - 将 [VariantStuff.jvm.kt](file:///C:/Android/pano-scrobbler/composeApp/src/jvmMain/kotlin/com/arn/scrobble/utils/VariantStuff.jvm.kt) 中的 `githubApiUrl` 从上游原仓库 `kawaiiDango/pano-scrobbler` 重定向至个人 Fork 仓库 `xiong071411/pano-scrobbler`，防止桌面端自动更新将定制版覆盖回不带 MusicMark 的上游版本。

3. **新增 Android 手机端“无障碍后台保活”与 `NLService` 断连自动恢复能力**：
   - 新增纯 Kotlin 策略类 [KeepAliveRebindPolicy.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/media/KeepAliveRebindPolicy.kt) 及对应单测 [KeepAliveRebindPolicyTest.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonTest/kotlin/com/arn/scrobble/media/KeepAliveRebindPolicyTest.kt)，实现 `Settings.Secure` 全名/简写组件名兼容解析，以及按 `60s -> 120s -> 300s` 冷却退避的重绑决策（在记录总开关关闭或未授出通知使用权时绝不触发）。
   - 在 [NLService.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/media/NLService.kt) 中暴露同进程内存标志 `NLService.isListenerConnected`（覆写 `onListenerDisconnected()` 并在连接/解绑/销毁时同步更新）。
   - 新增运行于 `:bgScrobbler` 后台进程的 [KeepAliveAccessibilityService.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/media/KeepAliveAccessibilityService.kt) 与配置文件 [keep_alive_accessibility_config.xml](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/res/xml/keep_alive_accessibility_config.xml)（`canRetrieveWindowContent="false"`、仅订阅 5 秒节流的 `typeWindowStateChanged`），在 [AndroidManifest.xml](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/AndroidManifest.xml) 注册后，既可通过无障碍服务绑定提升 `:bgScrobbler` 进程保活抗冻等级，又能在检测到 `NLService` 意外断开时自动调用 `NotificationListenerService.requestRebind()` 拉起恢复。
   - 在 [AndroidStuff.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/utils/AndroidStuff.kt)、[PlatformSpecificPrefs.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/pref/PlatformSpecificPrefs.kt)、[PlatformSpecificPrefs.android.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/pref/PlatformSpecificPrefs.android.kt)、[PrefsScreen.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/pref/PrefsScreen.kt) 与 [FixItDialog.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/onboarding/FixItDialog.kt) 中接入“无障碍保活”设置入口与未开启引导（非 TV 设备可见），并在从系统设置页返回时实时刷新开启状态。

4. **版本号升级与云端 CI 门禁与打包**：
   - 将 [version.txt](file:///C:/Android/pano-scrobbler/version.txt) 由 `448` 升至 `449`（对应 `VER_CODE = 449`，`VER_NAME = "4.49"` / `"4.49 GH"`）。
   - 将 `KeepAliveRebindPolicyTest` 纳入 [.github/workflows/ci.yml](file:///C:/Android/pano-scrobbler/.github/workflows/ci.yml) 与 [.github/workflows/releases.yml](file:///C:/Android/pano-scrobbler/.github/workflows/releases.yml) 单元测试门禁，全程遵循不在本地构建原则交由 GitHub Actions 云端验证与产出多端安装包。

---

### 问题回溯与根因分析

1. **桌面端 MusicMark 无法上报（`Serializer for class 'MusicMarkBatchRequest' / 'MusicMarkListenRequest' is not found`）**：
   - 核查桌面端运行数据目录 `%APPDATA%\pano-scrobbler\data\panodb.db` 的 `PendingScrobbles` 表与现场截图，发现两条待上报记录分别报错 `Serializer for class 'MusicMarkBatchRequest' is not found`（批量接口 `/api/listens/batch`）与 `Serializer for class 'MusicMarkListenRequest' is not found`（单条接口 `/api/listens`）。
   - **根因**：`MusicMarkApiClient` 发送 POST 请求时直接向 Ktor `setBody(...)` 传入实体对象，触发 `ContentNegotiation` 内部 `kotlinx.serialization.serializer(typeInfo)` 的运行时反射查找；而桌面端使用 GraalVM Native Image 打包且 [desktopApp/build.gradle.kts](file:///C:/Android/pano-scrobbler/desktopApp/build.gradle.kts) 开启了 `--exact-reachability-metadata`，GraalVM 原生镜像不识别 AndroidX `@Keep` 注解且未配置相关类反射元数据，导致请求体序列化必败（而响应体解析使用 `decodeFromString<T>` 编译期静态内联，因此 `/api/ping` 与 `GET /api/listens` 能正常读取历史）。
   - **额外核查**：通过 SSH 登录 `139.196.101.103` 检查线上 MusicMark 服务（`pm2` 托管 `/www/wwwroot/musicmark/src/server.js`，端口 `3000`），确认服务端接口与数据库完全正常；同时发现桌面端安装的是 `4.47`，且已自动从原仓库下载了原版 `4.48` 更新包到 `%APPDATA%\pano-scrobbler\updates\pano-scrobbler-update.exe`。

2. **手机端“仍上报歌词、大量漏报、且当前播放完全不记录”的实机根因**：
   - 通过无线 ADB（`RMX3800`）核查 `dumpsys package com.arn.scrobble`，发现手机端实际安装版本仍是 **`4.47 GH`**（`versionCode=447`，安装时间 `2026-11-28 20:12:19`），**尚未升级至包含 QQ 音乐外发歌词还原修复的 `4.48+` 构建包**。
   - 实时 `dumpsys media_session` 与 `dumpsys notification --noredact` 抓包验证：QQ 音乐播放时依然将 `MediaSession` 的 `title` 覆盖为实时歌词（如 `朝暮不变沧田桑海`、`橘子汽水和落叶`）、`artist` 拼为 `待花开-封茗囧菌` / `我们超合拍-暖暖Nikki`，而其 `MediaStyle` 通知仍保留真实歌名与歌手，配合新版 `LyricsBroadcastMetadataResolver` 即可准确还原。
   - 针对“当前正在播放却完全无记录”的问题，通过 `dumpsys notification`、`dumpsys activity services` 与 `dumpsys activity processes` 实测确认：`NLService` 虽拥有 `enabled_notification_listeners` 权限，但在 `Live notification listeners` 中已彻底掉线，`:bgScrobbler` 进程处于 `ExecutingServices: 0`、`virtualFreeze: true` 状态并被 ColorOS Hans 后台冻结限制（同时未加入系统电池优化白名单且未开启无障碍保活），因此完全无法收到媒体回调。

---

### 受影响文件与关键点

| 文件 | 变更性质 | 关键点说明 |
| :--- | :--- | :--- |
| [MusicMarkDataClasses.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMarkDataClasses.kt) | 修改 | `MusicMarkAuthConfig.encode` / `decode` 改用显式 `serializer()` |
| [MusicMarkApiClient.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMarkApiClient.kt) | 修改 | 新增 `setStaticJsonBody` 与显式 `DeserializationStrategy` 版 `decodeBody`，彻底移除运行时反射序列化 |
| [MusicMark.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMark.kt) | 修改 | 简化 `MusicMarkTransport.withClient`，直接复用 `Requesters` 基础客户端并移除 `ContentNegotiation` 包装 |
| [MusicMarkTest.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonTest/kotlin/com/arn/scrobble/api/musicmark/MusicMarkTest.kt) | 修改 | 测试客户端去除 `ContentNegotiation`，显式断言发送体为 `TextContent` 且为 `application/json` |
| [VariantStuff.jvm.kt](file:///C:/Android/pano-scrobbler/composeApp/src/jvmMain/kotlin/com/arn/scrobble/utils/VariantStuff.jvm.kt) | 修改 | `githubApiUrl` 重定向至 `xiong071411/pano-scrobbler` |
| [KeepAliveRebindPolicy.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/media/KeepAliveRebindPolicy.kt) | 新增 | 跨平台纯 Kotlin 无障碍/通知设置解析及指数退避重绑决策器 |
| [KeepAliveRebindPolicyTest.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonTest/kotlin/com/arn/scrobble/media/KeepAliveRebindPolicyTest.kt) | 新增 | 覆盖设置串兼容格式、禁用门控、退避冷却与重连重置单测 |
| [NLService.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/media/NLService.kt) | 修改 | 维护 `@Volatile isListenerConnected` 连接态并覆写 `onListenerDisconnected()` |
| [KeepAliveAccessibilityService.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/media/KeepAliveAccessibilityService.kt) | 新增 | `:bgScrobbler` 进程无障碍保活服务，热路径 O(1) 检测并在 `NLService` 断连时退避拉起 `requestRebind` |
| [keep_alive_accessibility_config.xml](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/res/xml/keep_alive_accessibility_config.xml) | 新增 | 无障碍服务最小权限配置（禁读窗口内容、5 秒事件节流） |
| [AndroidManifest.xml](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/AndroidManifest.xml) | 修改 | 注册 `KeepAliveAccessibilityService` 至 `:bgScrobbler` 进程 |
| [AndroidStuff.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/utils/AndroidStuff.kt) | 修改 | 新增 `isKeepAliveAccessibilityEnabled` 与 `openAccessibilitySettings`（含降级兜底） |
| [PlatformSpecificPrefs.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/pref/PlatformSpecificPrefs.kt) | 修改 | 声明 `prefKeepAliveAccessibility` 跨平台接口 |
| [PlatformSpecificPrefs.android.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/pref/PlatformSpecificPrefs.android.kt) | 修改 | 实现“无障碍保活”设置条目（返回自动刷新状态 + 引导 Toast） |
| [PlatformSpecificPrefs.jvm.kt](file:///C:/Android/pano-scrobbler/composeApp/src/jvmMain/kotlin/com/arn/scrobble/pref/PlatformSpecificPrefs.jvm.kt) | 修改 | 桌面端 `prefKeepAliveAccessibility` 空实现 |
| [PrefsScreen.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/pref/PrefsScreen.kt) | 修改 | 在后台常驻通知下方挂接无障碍保活设置入口 |
| [FixItDialog.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/onboarding/FixItDialog.kt) | 修改 | 非 TV 且未开启无障碍保活时展示快速跳转引导按钮 |
| `strings*.xml`（Android 与 Compose `values` / `values-zh`） | 修改 | 新增无障碍保活名称、说明、开启状态及引导提示中英文文案 |
| [version.txt](file:///C:/Android/pano-scrobbler/version.txt) | 修改 | 版本号升至 `449`（`4.49` / `4.49 GH`） |
| [ci.yml](file:///C:/Android/pano-scrobbler/.github/workflows/ci.yml) / [releases.yml](file:///C:/Android/pano-scrobbler/.github/workflows/releases.yml) | 修改 | 单测门禁新增 `KeepAliveRebindPolicyTest` |

**跨平台影响范围**：
- **Windows / Linux 桌面端**：修复 MusicMark POST 请求体在 GraalVM Native Image 下 `Serializer not found` 问题并修正自动更新检查仓库地址；无障碍保活在桌面端为 no-op，不影响桌面端任何运行路径。
- **Android 手机 / 平板**：继承 `4.48` 的 QQ 音乐外发歌词还原修复，并新增可选的“无障碍保活”开关及断连自恢复机制。
- **Android TV**：无障碍保活设置入口与 `FixItDialog` 引导均通过 `!PlatformStuff.isTv` 屏蔽，不影响 TV 端界面。

---

### 行为变更明细

1. **MusicMark 客户端请求与传输**：
   - `POST /api/listens` 与 `POST /api/listens/batch` 请求体不再依赖 Ktor `ContentNegotiation` 反射序列化，统一由 `musicMarkJson.encodeToString(serializer, payload)` 预先生成 JSON 文本发送。
   - 登录认证串编码/解码、所有响应体与错误体解析均显式传入编译期生成的 `KSerializer` / `DeserializationStrategy`。
2. **桌面端自动更新源**：
   - 桌面端检查更新改为请求 `https://api.github.com/repos/xiong071411/pano-scrobbler/releases/latest`。
3. **Android 端无障碍保活（默认未强制开启，需用户在系统无障碍设置手动授权）**：
   - 设置页（“设置 -> 听歌记录 -> 无障碍保活”）与后台保活诊断弹窗（`FixItDialog`）新增无障碍保活入口与实时状态显示。
   - 用户授权开启后，系统在 `:bgScrobbler` 后台进程拉起 `KeepAliveAccessibilityService`；仅当 `scrobblerEnabled == true`、通知监听权限已授予且 `NLService.isListenerConnected == false` 时，才按 `0s -> 60s -> 120s -> 300s` 冷却阶梯触发 `NotificationListenerService.requestRebind()`。

---

### 验收用例与标准

1. **云端自动化单测与全平台打包实测通过**：
   - 遵循不在本地构建要求，全部编译、单元测试与多端二进制打包均在个人 Fork（`xiong071411/pano-scrobbler`）GitHub Actions 云端执行验证：
   - **`CI` 自动单测实测通过**（[`CI` Run #48943305547](https://github.com/xiong071411/pano-scrobbler/actions/runs/48943305547)，提交 `ad8c5ddd`，耗时 `6m11s`）：`:composeApp:jvmTest` 与 `:composeApp:testAndroidHostTest` 下 `MusicMarkTest`、`KeepAliveRebindPolicyTest`、`LyricsBroadcastMetadataResolverTest`、`AppExclusionPolicyTest`、`TealTest`、`DesktopTests` 全部通过。
   - **`Build binaries` 全平台打包实测通过**（[`Build binaries` Run #48943317542](https://github.com/xiong071411/pano-scrobbler/actions/runs/48943317542)，`workflow_dispatch`，`run-tests=true`、`upload-release=false`）：
     - 首轮 `Build on ubuntu-24.04` 遇 Gradle Plugin Portal 偶发拉取 `org.gradle.toolchains.foojay-resolver-convention:1.0.0` 失败；经 `--failed` 重试后全部 Job 通过：
       - `Run unit tests`：`5m19s`（`success`）
       - `Build on ubuntu-24.04`：`17m01s`（`success`，含 `androidApp:assembleReleaseGithub` 与 Linux x64 Native Image）
       - `Build on windows-2025-vs2026`：`12m23s`（`success`，含 GraalVM Native Image 与 Inno Setup 安装包）
       - `Build on ubuntu-24.04-arm`：`10m25s`（`success`，Linux arm64 包）
   - **已拉取到本地桌面目录的安装包产物**（目录：`C:\Users\熊赫\Desktop\PanoScrobbler--MusicMark构建包`）：
     - Android 安装包：`pano-scrobbler-android-universal.apk` / `pano-scrobbler-android-universal-4.49.apk`（`9,431,353` 字节，artifact ID `16603358372`）
     - Windows 安装包：`pano-scrobbler-windows-x64.exe` / `pano-scrobbler-windows-x64-4.49.exe`（`43,645,643` 字节，artifact ID `16603998411`，实测 `FileVersion = 4.49`）
2. **桌面端手动验收路径（Windows 安装包）**：
   - 安装云端构建出的 Windows `4.49` 安装包并运行（注意先清理旧版缓存或覆盖安装）；
   - 若电脑端与手机/手表希望写入同一 MusicMark 用户，确认登录账号一致；
   - 点击待记录队列中的“重试”或播放一首完整歌曲，确认不再报 `Serializer for class 'MusicMarkBatchRequest' / 'MusicMarkListenRequest' is not found`，且服务端 `/www/wwwroot/musicmark/data/db.json` 成功入库对应记录。
3. **手机端手动验收路径（Android `4.49 GH` APK）**：
   - 安装云端构建出的 `4.49 GH` APK（如曾使用不同签名安装 `4.47 GH`，需先卸载旧包或保留配置导出后重装）；
   - 打开 App 确认总开关开启、开启常驻通知，并在“设置 -> 无障碍保活”中跳转到系统无障碍页面开启“Pano Scrobbler 后台保活”，返回设置页确认状态刷新为“已开启”；
   - 在手机系统耗电管理允许完全后台运行并确认“通知使用权”开启后，使用 QQ 音乐播放带歌词广播的曲目，验证记录歌名/歌手不再是歌词内容且不再出现整小时漏报，切回后台听歌时监听稳定不断连。

---

### 性能与功耗评估

1. **桌面端内存与 CPU**：
   - 移除 `MusicMarkTransport` 内部的 `Mutex` 与 `HttpClient.config { install(ContentNegotiation) }` 包装层，直接复用共享 `Requesters.baseKtorClient` / `baseKtorTrustAllClient`，在 GraalVM `-R:MaxHeapSize=300M` 限制下内存占用更低。
2. **Android `:bgScrobbler` 后台功耗**：
   - `KeepAliveAccessibilityService` 设置 `canRetrieveWindowContent="false"`、`accessibilityEventTypes="typeWindowStateChanged"` 与 `notificationTimeout="5000"`，不解析视图树、不驻留额外线程或轮询定时器；
   - `onAccessibilityEvent` 热路径在 `NLService.isListenerConnected == true` 时仅读取一次内存 `@Volatile` 变量即返回，零 I/O、零内存分配；断连重绑失败时严格按 `60s -> 120s -> 300s` 冷却退避。
3. **R8 混淆、AndroidManifest 与 GraalVM Native Image 护栏**：
   - 桌面端所有 MusicMark 请求/响应/凭据类改为显式 `serializer()` 静态调用，彻底消除 `--exact-reachability-metadata` 下的反射缺失风险；
   - Android 端 `KeepAliveAccessibilityService` 已在 `AndroidManifest.xml` 静态声明并配置 `BIND_ACCESSIBILITY_SERVICE`，Android Gradle Plugin / R8 会自动保留服务入口类与无参构造器，不引入额外反射或 Room 数据库变更（`PanoDb` 维持版本 `21`）。

---

### 风险与回滚策略

1. **主要风险点**：
   - **签名覆盖安装兼容性**：若个人 Fork 仓库未配置固定 `ANDROID_KEYSTORE_JKS` Secret，云端 CI 生成的 APK 使用临时签名证书，直接覆盖手机上旧版 `4.47 GH` 可能提示签名不一致，需卸载旧版后重装。
   - **ColorOS / realme 特殊权限拦截**：部分国产 ROM 对无障碍服务及受限设置（Android 13+ 侧载 APK 的“受限制的设置”）需在应用信息右上角允许受限设置后才可打开无障碍开关；开启前无障碍保活不会影响常规功能。
   - **本地尚未配置更新源 Release**：`VariantStuff.jvm.kt` 指向 `xiong071411/pano-scrobbler` 后，若个人 Fork 尚未发布 GitHub Release，`releases/latest` 会返回 404，更新检查会安全提示无更新或跳过，不会误覆盖安装原版。
2. **回滚策略**：
   - 所有修改均位于特性分支 `feat/musicmark-exclude-limusic` 且未修改数据库 schema；可通过 `git revert` 对应提交安全回退全部代码更改。

---

### 版本信息与变更摘要

- **应用版本信息**（读取自根目录 [version.txt](file:///C:/Android/pano-scrobbler/version.txt) 与 [build.gradle.kts](file:///C:/Android/pano-scrobbler/build.gradle.kts)）：
  - `version.txt`: `449`（由 `448` 升级）
  - `VER_CODE`: `449`
  - `VER_NAME`: `"4.49"`（GitHub 渠道构建为 `"4.49 GH"`）
  - `APP_ID`: `com.arn.scrobble`
- **基线与分支**：
  - 当前开发分支：`feat/musicmark-exclude-limusic`
- **变更摘要**：
  - 修复桌面端 GraalVM Native Image 下 `MusicMarkListenRequest` / `MusicMarkBatchRequest` 序列化失败导致的 MusicMark 无法上报 bug；
  - 修复桌面端自动更新地址指向上游原版仓库导致的覆盖风险；
  - 新增手机端可选“无障碍保活”服务（共享 `:bgScrobbler` 进程、自动退避重绑 `NLService`）及设置/诊断 UI 入口与单元测试；
  - 升级版本号至 `449` 并接入云端 CI 测试与多端打包流程。
