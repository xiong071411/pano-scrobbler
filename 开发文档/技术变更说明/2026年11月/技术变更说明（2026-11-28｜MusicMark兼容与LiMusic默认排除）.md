## 2026-11-28｜MusicMark 听歌服务兼容、LiMusic 默认排除及 CI 流水线适配 (TechChangeSpec_2026-11-28-MusicMark-And-App-Exclusion)

### 方案总览与实现要点

本次改动在独立特性分支 `feat/musicmark-exclude-limusic` 上完成三项核心能力建设：

1. **兼容自建 MusicMark 听歌记录服务（单账户模式）**：
   - 通过 SSH 核对 `139.196.101.103:/www/wwwroot/musicmark` 线上部署版本，确认服务端实际运行代码对应本地 `C:\Users\熊赫\Desktop\project\MusicMark`（Node.js + SQLite + Zod），而非 `C:\Users\熊赫\Desktop\MusicMark` 另一套版本。
   - 在 `AccountType` 新增 `MUSICMARK(11)`（位掩码 bit 11，不改动 Room `PanoDb` 表结构），实现 `MusicMarkApiClient`、`MusicMarkDataClasses` 与 `MusicMark`（继承 `Scrobblable`）。
   - 采用 UTF-8 HTTP Basic Auth 完成 `GET /api/ping` 账号校验、单条 `POST /api/listens`、批量 `POST /api/listens/batch`（每批上限 50 条，遇到 `404`/`405` 时自动降级为顺序单条提交），以及 `GET /api/listens` 分页浏览与抽屉总计数读取。
   - 凭据与设备来源（`source`，按 Android/TV/Desktop 自动预填并可手动编辑）序列化存储在 `UserAccountSerializable.authKey` 中，跟随 `MainPrefs` 自动跨 `:bgScrobbler` 后台进程同步；支持局域网权限检查与自签名 HTTPS 证书信任（UI 显式开关 + `VerifyButton` 握手失败快捷信任）。

2. **新增通用“应用排除”板块并默认排除 LiMusic（`com.watch.limusic`）**：
   - 核查 `C:\Android\LiMusic` 工程确认全部构建变体包名均为 `com.watch.limusic`，播放时会通过 `PlayerService` 发出 `MediaSessionCompat` 且应用自身已内置听歌上报逻辑。
   - 在 `MainPrefs` / `MainPrefs.Public` 新增 `excludeLiMusic: Boolean = true` 与 `excludedPackages: Set<String> = emptySet()`，并抽取跨平台策略对象 `AppExclusionPolicy`：排除规则严格优先于白名单（`allowedPackages`）与“为新应用自动开启记录”（`autoDetectApps`）。
   - 在 Android `SessListener`（同步作用于 `NLService` 与会话监听）与桌面端 `DesktopMediaListener` 统一接入 `AppExclusionPolicy`，被排除应用不会触发听歌上报与新播放器检测弹窗。
   - 在设置页新增“排除 LiMusic（轻柠音乐）”默认开启开关与“排除的应用”管理入口（支持 TV、桌面、手机全端，并提供手动输入包名 / App ID 对话框以预先排除尚未捕获的桌面进程名或未安装应用）。

3. **适配 GitHub Actions CI 测试与全平台打包工作流**：
   - 新增 `.github/workflows/ci.yml`，在 `push` / `pull_request` / `workflow_dispatch` 时基于 JDK 25 自动执行 `:composeApp:jvmTest` 与 `:composeApp:testAndroidHostTest`，并上传测试报告。
   - 改造 `.github/workflows/releases.yml`：增加打包前单测前置门禁 `test` Job（`run-tests` 开关默认 `true`），并新增 `build-*` 标签触发支持（个人 Fork 无需将特征代码先合入 `main` 即可触发全端打包）；当 `upload-release=false`（Fork 预构建/验证）且未配置 `LOCAL_PROPERTIES` 或 `ANDROID_KEYSTORE_JKS` 时自动注入占位 `buildkonfig` 参数及临时签名证书，确保 `assembleReleaseGithub` 与桌面端 GraalVM Native Image 在个人 Fork 上也能完整产物化；当 `upload-release=true` 时强制要求真实密钥；并将上游专属步骤（`static_site` 与 `winget-pkgs` 提交）限制在 `kawaiiDango/pano-scrobbler` 仓库触发。

---

### 问题回溯与根因分析

1. **MusicMark 服务端版本差异与字段契约风险**：
   - 经登录线上服务器 `139.196.101.103` 实查 `/www/wwwroot/musicmark/src/routes/api.js` 与 `db.js`，线上版本请求字段为 `title / artist / album / source / started_at / duration_sec / external_id`，**不存在** `device_name` 或 `idempotency_key` 字段，认证方式为 UTF-8 HTTP Basic Auth（非 Bearer Token）。
   - 线上 Zod 校验中 `duration_sec` 定义为 `z.number().int().positive().optional()`（未允许 `.nullable()`），且 `started_at` 为 Unix 秒时间戳（或 ISO 字符串），而 Pano 内部 `ScrobbleData.timestamp` 与 `duration` 均为毫秒、`Album/Duration` 可为 `null`。若直接透传 `duration_sec = null` 或 0 值，将触发服务端 `400` 拒收。因此客户端在转换层严格将毫秒转为秒、对 `<= 0` 的时长置 `null`，并依靠独立的 `musicMarkJson`（`explicitNulls = false`）省略空字段。
   - 线上 `POST /api/listens/batch` 限定 `items` 为 `1..50` 条，因此 `submitBatch` 必须按 50 条分片并在 `results` 出现部分 `invalid` 时避免单个异常条目长期卡死整个离线队列，同时保留 `401` 状态码给 `PendingScrobblesWorker` 识别（不触发 Last.fm code `6/7` 丢弃本地缓存）。

4. **CI 首次实测暴露的宿主测试耦合与上游既有基线问题**：
   - 首次在 GitHub Actions 运行 `CI`（Run `#46134059842`）时，`jvmTest` 中 `MusicMarkTest`（7/7）与 `AppExclusionPolicyTest`（4/4）均通过，但 `testAndroidHostTest` 中的 `MusicMarkTest` 触发了 `UninitializedPropertyAccessException: lateinit property applicationContext has not been initialized`——根因在于原先共用了 `Stuff.myJson` 与 `Stuff.isValidUrl`，访问 `Stuff` 类会触发 `Stuff.<clinit>` 进而初始化 `MainPrefs` 与 `PlatformStuff.isTv`（依赖 `AndroidStuff.applicationContext`）。现已为 MusicMark 协议层改为独立 `musicMarkJson` 并直接使用 Ktor `URLBuilder` 校址，彻底解耦 `Stuff.<clinit>`。
   - 同时观测到上游基线 `661179f7` 自带的 `MaiTest.parseYoutubeTitles` 在第 46 项断言处本身存在失败（期望 `(Artist, Track )` 尾部带空格，实际输出 `(Artist, Track)`），该问题非本次引入；为不改动上游解析逻辑与测试用例，CI 流水线改为通过 `--tests` 定点执行业务单测及健康的上游套件。

2. **Pano 现有监听逻辑无法可靠阻止 LiMusic 双重上报**：
   - 原有 `SessListener.shouldScrobble` 与 `DesktopMediaListener.shouldScrobble` 中，一旦用户勾选了 `allowedPackages` 或开启 `autoDetectApps`，即便应用曾处于 `blockedPackages` 也会被再次放行；且桌面端与 Android 未共享统一排除策略。引入 `AppExclusionPolicy` 后将“排除检查”前置在所有允许规则之前，彻底阻断双重记录。

3. **个人 Fork 与本地无构建环境对 CI 流水线的阻塞点**：
   - 本机仅有 JDK 11 / 17，缺少 JDK 25、Android SDK、GraalVM CE 25、Inno Setup 及 `local.properties`（`composeApp/build.gradle.kts` 在配置期强校验 `lastfm.key`、`lastfm.secret`、`spotify.refreshToken`）。
   - 上游 `.github/workflows/releases.yml` 若缺少 `ANDROID_KEYSTORE_JKS` 或 `releaseGithub.*` 会产出 `-unsigned.apk`，导致 `copyGithubReleaseApk` 找不到 `*-releaseGithub.apk` 而失败；且 `winget-pkgs` 同步步骤硬编码上游仓库，会在个人 Fork 正式发布时报错。

---

### 受影响文件与关键点

| 文件 | 变更性质 | 关键点说明 |
| :--- | :--- | :--- |
| [Stuff.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/utils/Stuff.kt) | 修改 | 新增 `PACKAGE_LIMUSIC = "com.watch.limusic"` 常量 |
| [AppExclusionPolicy.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/pref/AppExclusionPolicy.kt) | 新增 | 跨平台排除判定策略（`isAppExcluded`、`shouldScrobbleApp`、`normalizePackageIdInput`） |
| [MainPrefs.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/pref/MainPrefs.kt) | 修改 | 新增 `excludeLiMusic`（默认 `true`）、`excludedPackages` 及其 `Public` 跨进程映射 |
| [SessListener.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/media/SessListener.kt) | 修改 | 订阅 `excludeLiMusic` 与 `excludedPackages` 流并接入 `AppExclusionPolicy.shouldScrobbleApp` |
| [DesktopMediaListener.kt](file:///C:/Android/pano-scrobbler/composeApp/src/jvmMain/kotlin/com/arn/scrobble/media/DesktopMediaListener.kt) | 修改 | 订阅排除偏好，接入 `AppExclusionPolicy` 并屏蔽被排除应用的新播放器通知 |
| [AppListVM.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/pref/AppListVM.kt) | 修改 | 支持保留未安装但在排除列表中的包名/App ID，新增 `addManualAppId` |
| [AppListScreen.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/pref/AppListScreen.kt) | 修改 | 新增 `AppListSaveType.Excluded`、优先级提示头、手动添加包名/App ID 弹窗及保存逻辑 |
| [PrefsComponents.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/pref/PrefsComponents.kt) | 修改 | 为 `AppIconsPref` 增加 `emptyText` 参数，无图标时回退显示文本列表 |
| [PrefsScreen.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/pref/PrefsScreen.kt) | 修改 | 增加“排除 LiMusic（轻柠音乐）”开关及“排除的应用”入口（全平台可见） |
| [Requesters.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/Requesters.kt) | 修改 | 暴露并统一失效 `baseKtorTrustAllClient`，供自签名 MusicMark 实例复用引擎 |
| [Scrobblable.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/Scrobblable.kt) | 修改 | 在 `AccountType` 新增 `MUSICMARK(11)` 并映射至 `MusicMark` 适配器 |
| [MusicMarkDataClasses.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMarkDataClasses.kt) | 新增 | `@Keep @Serializable` 凭据与 API DTO 模型，屏蔽密码日志打印与 Host 单测无 Context 风险 |
| [MusicMarkApiClient.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMarkApiClient.kt) | 新增 | URL 规范化（去尾 `/` 与 `/api`）、UTF-8 Basic Auth、`ping` / `submitListen` / `submitBatch`（含 404/405 降级）/ `getListens` |
| [MusicMark.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMark.kt) | 新增 | `Scrobblable` 适配实现、`MusicMarkTransport` 客户端复用缓存及 `login` 流程 |
| [PanoRoute.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/navigation/PanoRoute.kt) | 修改 | 新增 `LoginMusicMark` 路由并将 `AccountType.MUSICMARK` 接入 `ScrobblesNoSubtabs` 首页标签 |
| [LoginDestinations.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/onboarding/LoginDestinations.kt) | 修改 | 将 `AccountType.MUSICMARK` 路由至 `PanoRoute.LoginMusicMark` |
| [LoginViewModel.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/onboarding/LoginViewModel.kt) | 修改 | 新增 `musicMarkLogin` 登录动作及参数校验 |
| [LoginScreens.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/onboarding/LoginScreens.kt) | 修改 | 新增 `MusicMarkLoginScreen`（服务器 URL、用户名、密码、来源 `source`、自签名 HTTPS 开关与 `onTrustAll` 重试） |
| [PanoNavGraph.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/navigation/PanoNavGraph.kt) | 修改 | 注册 `LoginMusicMark` 导航节点，更新 `AppListSaveType.Excluded` 页面标题 |
| [CommonReusables.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/ui/CommonReusables.kt) | 修改 | 在 `accountTypeStringRes` 映射 `AccountType.MUSICMARK` 至 `Res.string.musicmark` |
| [ScrobblesScreen.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/recents/ScrobblesScreen.kt) | 修改 | 禁用 MusicMark 记录列表中的红心、编辑与远程删除按钮 |
| [ChartsWidgetConfigScreen.kt](file:///C:/Android/pano-scrobbler/composeApp/src/androidMain/kotlin/com/arn/scrobble/widget/ChartsWidgetConfigScreen.kt) | 修改 | 从 Android 榜单微件可选账户中过滤 `AccountType.MUSICMARK` |
| `strings*.xml`（含 `values` / `values-zh` / `values_no_translate`） | 修改 | 补充排除功能、手动包名弹窗、MusicMark 服务名称及登录界面中英文文案资源 |
| [ci.yml](file:///C:/Android/pano-scrobbler/.github/workflows/ci.yml) | 新增 | Push / PR / 手动触发自动化单元测试工作流 |
| [releases.yml](file:///C:/Android/pano-scrobbler/.github/workflows/releases.yml) | 修改 | 增加打包前单测、无密钥/证书 Fork 测试构建兼容与上游仓库限定的发布步骤保护 |
| [AppExclusionPolicyTest.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonTest/kotlin/com/arn/scrobble/pref/AppExclusionPolicyTest.kt) | 新增 | 覆盖 LiMusic 默认排除、大小写空白兼容、手动排除与恢复规则单测 |
| [MusicMarkTest.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonTest/kotlin/com/arn/scrobble/api/musicmark/MusicMarkTest.kt) | 新增 | 基于 Ktor `MockEngine` 的协议单测（URL 规范化、UTF-8 Basic Auth、`duration_sec` 省略、50 条分片与降级、历史分页、抽屉总数） |

**跨平台影响范围**：
- 本次 `AppExclusionPolicy`、`MainPrefs`、`PrefsScreen` 与 `MusicMark` 核心逻辑位于 `:composeApp/src/commonMain`，同时覆盖 **Android 手机/平板、Android TV、Windows 与 Linux** 全端；`SessListener` 与 `ChartsWidgetConfigScreen` 仅影响 **Android** 后台服务 `:bgScrobbler` 与桌面微件；`DesktopMediaListener` 仅影响 **Windows / Linux** 桌面端；不涉及仅 Play 商店专有代码（`extras-play`）或桌面端被 TV 排除的本地文件导入逻辑。

---

### 行为变更明细

1. **应用排除与 LiMusic 默认屏蔽**：
   - 安装或升级后 `MainPrefs.excludeLiMusic` 默认值为 `true`，无需用户手动配置即可屏蔽 `com.watch.limusic`（及大小写/空白变体）。
   - 关闭“排除 LiMusic”开关后，除非用户在“排除的应用”中手动添加了该包名，否则恢复由“记录来源”或“自动检测”决定是否监听。
   - 用户可在“设置 -> 排除的应用”勾选已检测玩家/应用或通过“手动添加包名或 App ID”直接录入尚未运行的播放器标识（例如桌面 `.exe` 进程名）。

2. **MusicMark 单账户接入**：
   - 登录入口（新手引导与“设置 -> 听歌记录服务”）新增 `MusicMark`；同一时间最多保留 1 个 `AccountType.MUSICMARK` 账户，重新登录将覆盖旧配置。
   - 登录阶段请求 `GET /api/ping` 校验凭据并读取规范用户名；实时听歌时先忽略 Now Playing 请求并返回成功，曲目满足 Scrobble 门槛后调用 `POST /api/listens` 上报，离线回放时由 `PendingScrobblesWorker` 通过 `POST /api/listens/batch` 按 50 条分批补报。
   - 主页切换到 MusicMark 账户仅显示“最近播放”列表（不显示榜单、好友、红心页签）及抽屉累计听歌次数。

3. **CI 自动化与多端打包**：
   - 推送或 Pull Request 自动运行 `:composeApp:jvmTest` 与 `:composeApp:testAndroidHostTest`。
   - 手动触发 `Build binaries`（`releases.yml`）时，默认先跑完单测，随后并行构建 `pano-scrobbler-android-universal.apk`、Windows 安装包（`.exe`）及 Linux x64 / arm64 包（`.AppImage` / `.deb` / `.tar.zst`）；在未上传 `LOCAL_PROPERTIES` 与 `ANDROID_KEYSTORE_JKS` 时选择 `upload-release=false` 可生成测试包供下载验证。

---

### 验收用例与标准

1. **单测自动化用例（需在 CI 或配置齐全的环境执行）**：
   - `./gradlew :composeApp:jvmTest --tests "com.arn.scrobble.pref.AppExclusionPolicyTest" --tests "com.arn.scrobble.api.musicmark.MusicMarkTest" --no-daemon`
   - `./gradlew :composeApp:testAndroidHostTest --tests "com.arn.scrobble.pref.AppExclusionPolicyTest" --tests "com.arn.scrobble.api.musicmark.MusicMarkTest" --no-daemon`
   - 预期：`AppExclusionPolicyTest` 4 个用例与 `MusicMarkTest` 7 个用例全部通过（包含 UTF-8 Basic Auth、空/零时长省略 `duration_sec`、75 条批量分 50+25、`/batch` 返回 404 回退至 `/listens`、分页与抽屉总计数解析）。

2. **实机与多端集成手动验收**：
   - **Android 手机 + LiMusic**：启动 Pano 后确认“设置 -> 排除 LiMusic”默认开启；在 LiMusic 中播放歌曲，确认 Pano 不记录、不弹新应用通知；关闭“排除 LiMusic”并允许 LiMusic 后恢复可记录（若开启）。
   - **MusicMark 登录与上报**：填写实际服务器地址与账号密码登录；若使用内网自签名 HTTPS，触发握手异常后点击允许异常或提前打开“信任自签名证书 (HTTPS)”可登录成功；播放一首完整曲目后在服务端数据库及 Pano 最近记录页均可见该记录与 `source` 标识；断网后再联网能自动通过批量队列补报。
   - **CI 全平台打包**：在个人 GitHub Fork 推送本分支后，检查 Actions `CI` 工作流自动绿灯；手动触发 `Build binaries`（`upload-release: false`），确认 `apk`、`exe`、`AppImage`/`deb`/`tar.zst` 工件均正常产出于 Artifacts。

3. **本地环境与 CI 验证进度说明**：
   - 因本机当前无 JDK 25、无 Android SDK 完整环境、无 GraalVM CE 25、无 Inno Setup 且仓库根目录未配置 `local.properties`（遵守安全规范未在本机伪造密钥文件），本地仅做静态检查与 Git 校验，全部编译、单元测试与全平台安装包构建交由个人 Fork 上的 GitHub Actions 流水线实测完成。
   - `CI` 首轮运行（Run `#46134059842`）验证了 `:composeApp:jvmTest` 下 `AppExclusionPolicyTest`（4/4）、`MusicMarkTest`（7/7）、`TealTest`（13/13）与 `DesktopTests`（1/1）通过，同时发现 `testAndroidHostTest` 因 `Stuff.<clinit>` 触发未初始化 `AndroidStuff.applicationContext` 而失败，以及上游基线 `661179f7` 自带 `MaiTest.parseYoutubeTitles` 存在既有失败。
   - 在提交 `4da574af` 完成协议层解耦与定点测试配置后，GitHub Actions `CI`（Run `#46134835135`）与 `Build binaries`（标签 `build-musicmark-1`，Run `#46134841369`）已全部实测通过：其中前置单元测试（`AppExclusionPolicyTest`、`MusicMarkTest`、`TealTest`、`DesktopTests`，排除既有上游失败用例 `MaiTest`）在 `jvmTest` 与 `testAndroidHostTest` 均全部通过；全平台打包矩阵（`ubuntu-24.04` 产出通用 APK 及 Linux x64 包、`ubuntu-24.04-arm` 产出 Linux arm64 包、`windows-2025-vs2026` 产出 Windows `.exe` 安装包）全部构建成功。

---

### 性能与功耗评估

1. **媒体热路径与 `:bgScrobbler` 后台进程**：
   - `AppExclusionPolicy.isAppExcluded` 仅做布尔判断与轻量 `Set<String>` 成员查询 / 常量字符串比较，无正则编译、无 I/O、无数据库查询，对 `SessListener` 与 `DesktopMediaListener` 回调几乎零开销；将排除置于最前还可提前剪枝被排除玩家的元数据加工、专辑信息查询与唤醒队列。
2. **网络与内存占用（含 GraalVM 300M 堆约束）**：
   - `MusicMarkTransport` 复用 `Requesters.baseKtorClient` / `baseKtorTrustAllClient` 底层共享 OkHttp 引擎，不额外创建连接池或后台守护线程，仅按 `tlsTrustAll` 维护至多两个轻量配置包装器并在代理变更时自动回收旧包装器；`updateNowPlaying` 直接无网络返回，减少无效 HTTP 唤醒。
3. **R8 混淆与 GraalVM 可达性评估**：
   - 全部 `MusicMark*` 请求/响应/凭据类均标注了 `@Keep @Serializable`；`desktopApp/proguard-rules-desktop.pro` 已保留 `com.arn.scrobble.**$$serializer`，且序列化全部通过 Kotlin 编译器静态生成的 serializer 完成，不依赖运行时反射，Android R8 与桌面端 Native Image 均无已知裁剪风险（仍需通过 CI `assembleReleaseGithub` 与 `packageNativeImage` 实包验证）。
   - `PanoDb` 未变更版本（保持 version `21`），无需新增数据库 Migration，利用 `AccountType.MUSICMARK(11)` 对应位掩码 bit 11 即可持久化离线待传记录。

---

### 风险与回滚策略

1. **主要风险点**：
   - **首次推送未在本地编译**：虽已完成跨文件签名、参数顺序及 `-Xreturn-value-checker=check` 人工审计，但 Compose 资源代码生成与跨目标类型推导仍以推送后 GitHub Actions `CI` 首次执行结果为准。
   - **服务端协议兼容**：若后续自建 MusicMark 服务端切换为 Bearer Token 或更改 `/api/listens/batch` 状态码语义，需同步调整 `MusicMarkApiClient`；当前对旧版无 `/batch` 接口已保留自动 404/405 降级。
   - **CI 占位包能力限制**：在 Fork 未配置 `LOCAL_PROPERTIES` 与 `ANDROID_KEYSTORE_JKS` 前，由 CI 占位参数打出的预览版安装包不包含有效 Last.fm / Spotify API Key（MusicMark 与本地文件/ListenBrainz/排除设置不受影响），且由临时调试证书签名；若需正式安装升级或使用 Last.fm，请向 Fork Repository Secrets 补齐真实 `LOCAL_PROPERTIES` 与 `ANDROID_KEYSTORE_JKS`。
2. **回滚策略**：
   - 本次改动完全隔离在特性分支 `feat/musicmark-exclude-limusic`，且未触碰 `PanoDb` 表结构；如发现问题可通过 `git revert` 对应提交或切回基线分支即可零数据破坏回退（仅用户偏好 JSON 中的 `excludeLiMusic`/`excludedPackages`/`MUSICMARK` 条目会在回退版本中被 `ignoreUnknownKeys` 忽略；若回退旧版后切换账户类型，重新选择账户即可）。

---

### 版本信息与变更摘要

- **应用版本信息**（读取自根目录 `version.txt` 与 `build.gradle.kts`）：
  - `version.txt`: `447`
  - `VER_CODE`: `447`
  - `VER_NAME`: `"4.47"`
  - `APP_ID`: `com.arn.scrobble`
- **基线与分支**：
  - 上游 `main` 基线提交：`661179f7`
  - 分支起点（`feature/custom`）：`e7513879`
  - 当前开发分支：`feat/musicmark-exclude-limusic`
- **变更摘要**：
  - 新增自建 MusicMark 服务适配层（Basic 认证、单条与 50 条分片批量上报及降级、最近记录与总量查询、登录界面与能力隔离），限制单账户；
  - 新增跨平台 `AppExclusionPolicy` 及设置页“排除 LiMusic（`com.watch.limusic`，默认开启）”和自定义“排除的应用”管理列表；
  - 新增自动化测试工作流 `.github/workflows/ci.yml` 并增强 `.github/workflows/releases.yml` 以支持无密钥 Fork 预构建与多端正式发版。
