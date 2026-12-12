## 2026-12-12｜MusicMark 曲目级 ExternalId 与 Android 固定签名配置 (TechChangeSpec_2026-12-12-MusicMark-ExternalId-Fixed-Signing)

### 方案总览与实现要点

1. **MusicMark 曲目级稳定 `external_id`（区分运行平台与播放器，不含时间戳）**
   - 新增共享辅助类 [MusicMarkExternalId.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMarkExternalId.kt)，生成格式固定为 `pano:<os>:<player>:<trackHash16>` 的曲目级稳定标识符：
     - `<os>`：基于 `PlatformStuff.isTv`、`PlatformStuff.isDesktop` 与 `System.getProperty("os.name")` 归一化为 `android`、`android_tv`、`windows`、`linux`、`macos` 或 `desktop`；并通过 `runCatching` 保护，避免无 Android Context 的宿主单元测试触发初始化异常。
     - `<player>`：内置常见中英文桌面与移动端播放器 `PLAYER_ALIASES` 轻量映射表（全小写匹配，包含 Windows EXE、UWP Store AUMID、Android 包名），将如 `QQMusic.exe` / `com.tencent.qqmusic` → `qqmusic`、`Zhengbo.2255273EDB8A_9sbccy0fnkf5r!musiver` → `musiver`、`Microsoft.ZuneMusic_8wekyb3d8bbwe!Microsoft.ZuneMusic` → `zunemusic`、`com.netease.cloudmusic` / `cloudmusic.exe` → `netease` 等归一为统一短英文名；未命中映射表的播放器自动回退为全小写清洗后（剔除冒号、空白与特殊符号并限长 48 字符）的原始 `appId`，空白/缺失则记为 `unknown`。
     - `<trackHash16>`：对去除首尾空白并转小写后的 `title`、`artist`、`album` 采用长度前缀格式 `${len}:${text}` 严格拼接，计算 `SHA-256` 并取前 8 字节转 16 位小写十六进制字符串，数学上杜绝分隔符边界碰撞；不包含播放时间戳与时长，从而在同一平台与播放器下对同一曲目始终稳定唯一。
   - 在 [MusicMarkApiClient.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMarkApiClient.kt) 的 `ScrobbleData.toListenRequest(source, platform)` 中接入 `MusicMarkExternalId.build(...)`，单条上报（`POST /api/listens`）与批量上报（`POST /api/listens/batch`）均自动写入 `external_id` 字段。

2. **Android 持久化固定签名与 CI 自动注入**
   - 在本机工作区外生成持久化 PKCS12 发布密钥库（别名 `pano-github-release`，RSA 2048 位，有效期 10000 天），并将密钥库 Base64 编码及密码、别名分别写入个人 Fork 仓库 `xiong071411/pano-scrobbler` 的 4 个 GitHub Secrets：`ANDROID_KEYSTORE_JKS`、`ANDROID_KEYSTORE_STORE_PASSWORD`、`ANDROID_KEYSTORE_KEY_ALIAS`、`ANDROID_KEYSTORE_KEY_PASSWORD`（严禁提交密钥库或明文口令入仓）。
   - 更新 [.github/workflows/releases.yml](file:///C:/Android/pano-scrobbler/.github/workflows/releases.yml) 中 `Set up Android secrets` 步骤：当检测到 `ANDROID_KEYSTORE_JKS` 存在时，不仅还原 `androidApp/android-keystore.jks`，且在配置齐全上述密码与别名 Secret 时自动向临时 `local.properties` 写入 `releaseGithub.keystorePath`、`releaseGithub.storePassword`、`releaseGithub.alias`、`releaseGithub.password`，确保手动触发的 `upload-release=false` 构建与正式发布构建均使用同一固定签名证书，不再每次生成临时 365 天随机证书。

3. **版本号与 CI 测试门禁同步**
   - 将根目录 [version.txt](file:///C:/Android/pano-scrobbler/version.txt) 由 `449` 升级至 `450`（`4.50` / `4.50 GH`）。
   - 新增单元测试 [MusicMarkExternalIdTest.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonTest/kotlin/com/arn/scrobble/api/musicmark/MusicMarkExternalIdTest.kt)，并在 [.github/workflows/ci.yml](file:///C:/Android/pano-scrobbler/.github/workflows/ci.yml) 与 [.github/workflows/releases.yml](file:///C:/Android/pano-scrobbler/.github/workflows/releases.yml) 的 JVM 及 Android 宿主测试命令中追加 `--tests "com.arn.scrobble.api.musicmark.MusicMarkExternalIdTest"`。

---

### 问题回溯与根因分析

1. **MusicMark 记录缺少 `external_id`，难以区分播放平台与播放器来源**
   - `MusicMarkDataClasses.kt` 中的 `MusicMarkListenRequest` 已预留 `external_id: String? = null`，但 `MusicMarkApiClient.kt` 的 `ScrobbleData.toListenRequest()` 未填充该字段，导致上报至自建 MusicMark 实例后 `external_id` 恒为空。
   - 同时检查确认服务端 `listenSchema` 允许 `external_id` 为可选任意字符串，且服务端 `listenDedupKey` 仅依据 `[title, artist ?? '', album ?? '', Math.floor(started_at)]` 计算去重哈希，不依赖 `external_id`。因此采用**不含时间戳的曲目级稳定 ID**（`pano:<os>:<player>:<trackHash16>`）既不会阻碍同一首曲目在不同时刻的多次有效上报，又能精确标识记录来自哪个平台（如 `windows` / `android`）和哪个播放器（如 `qqmusic` / `musiver` / `zunemusic`）。

2. **GitHub Actions 手动构建每次产生新 Android 签名证书，导致无法覆盖安装**
   - 此前个人 Fork 未配置 `ANDROID_KEYSTORE_JKS` 与签名凭据 Secret，导致 `.github/workflows/releases.yml` 的 `Set up Android secrets` 每次走 `else` 分支现场运行 `keytool -genkeypair` 生成一次性随机私钥证书，造成每次更新包必须在手机上卸载旧版重装（丢失本地偏好、待同步队列、白名单播放器与无障碍/通知权限状态）。
   - 此外，原工作流即便配置了 `ANDROID_KEYSTORE_JKS`，若未额外维护完整 `LOCAL_PROPERTIES` Secret，`local.properties` 也不会包含 `releaseGithub.keystorePath` 等 4 项属性，使得 `androidApp/build.gradle.kts` 的 `signingConfigs.findByName("releaseGithub")` 无法读取固定签名配置。本次同步补齐 4 项 Secret 自动写入 `local.properties` 逻辑。

3. **过往对话与独立分支迭代脉络追溯**
   - **v4.47（2026-11-28）**：初次在独立分支 `feat/musicmark-exclude-limusic` 接入 MusicMark HTTP Basic 认证、`ping`、`POST /api/listens`、`POST /api/listens/batch`、404 自动回退单条上报、`GET /api/listens` 展示，以及默认排除轻柠音乐（`com.watch.limusic`）等国产播放器包名调整。
   - **v4.48**：排查手机端异常上报歌词及部分播放漏报问题，完善广播/状态过滤与桌面、移动端打包基线。
   - **v4.49（提交 `432fa5e6`）**：定位并修复 Windows GraalVM Native Image 打包中 `MusicMarkBatchRequest` 等 DTO 触发的 `Serializer for class ... is not found` 运行时异常（改为显式调用 `musicMarkJson.encodeToString` + `TextContent`）；补充 Android 无障碍保活服务 `KeepAliveAccessibilityService` 与 `KeepAliveRebindPolicy`；将桌面端 GitHub 版本更新检查 `githubApiUrl` 指向个人 Fork，并通过云端 CI 构建验证 `4.49` 成功向服务端批量上报 17 条记录。
   - **v4.50（本次）**：在以上稳定链路基础上补齐曲目级平台/播放器 `external_id`，并彻底解决 Android 构建包签名漂移无法覆盖安装的问题。

---

### 受影响文件与关键点

- **新增文件**
  - [MusicMarkExternalId.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMarkExternalId.kt)：实现 `defaultPlatform()`、`normalizePlatform()`、`normalizePlayerId()`（内置主流国内外桌面/移动端播放器短名映射表与清洗截断回退）、`trackHash16()`（SHA-256 16 位十六进制前缀）及 `build()`。
  - [MusicMarkExternalIdTest.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonTest/kotlin/com/arn/scrobble/api/musicmark/MusicMarkExternalIdTest.kt)：覆盖常用播放器映射、非典型 `appId` 清洗与 48 字符截断、大小写/空白/分隔符冲突防碰撞、跨播放器与跨平台哈希一致性、空白标题过滤及 `MockEngine` 下 `/api/listens` 与 `/api/listens/batch` 实际序列化报文校验。
- **修改文件**
  - [MusicMarkApiClient.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMarkApiClient.kt)：更新 `ScrobbleData.toListenRequest(source, platform)` 填充 `external_id`。
  - [.github/workflows/releases.yml](file:///C:/Android/pano-scrobbler/.github/workflows/releases.yml)：在 `Set up Android secrets` 中支持从 `ANDROID_KEYSTORE_*` Secrets 自动写出 `releaseGithub.*` 至 `local.properties`；并在 `test` 任务中加入 `MusicMarkExternalIdTest`。
  - [.github/workflows/ci.yml](file:///C:/Android/pano-scrobbler/.github/workflows/ci.yml)：在 JVM 与 Android 宿主测试命令中加入 `MusicMarkExternalIdTest`。
  - [version.txt](file:///C:/Android/pano-scrobbler/version.txt)：版本号由 `449` 升级为 `450`。
- **仓库外持久化资产（不入 Git）**
  - 个人密钥库位于本地 `~/.android/pano-scrobbler-release-github.jks` 与元信息备份，对应公钥证书 SHA-256 指纹：`D3:FF:CB:C9:56:50:53:EC:16:A2:73:D8:78:72:D7:0E:97:7F:28:88:4F:49:3A:C4:46:64:22:BA:D5:CA:9F:F3`，已同步托管至 `xiong071411/pano-scrobbler` GitHub Secrets。

---

### 行为变更明细

| 维度 | 变更前 (`v4.49`) | 变更后 (`v4.50`) |
| --- | --- | --- |
| `/api/listens` 与 `/api/listens/batch` 的 `external_id` | 恒为 `null`（被 JSON 省略） | 自动生成 `pano:<os>:<player>:<trackHash16>` |
| 播放器识别 | 仅 `source` 区分设备端，无法在单条记录区分 QQ音乐/音流/媒体播放器 | 通过 `<player>` 短名区分 `qqmusic`、`musiver`、`zunemusic`、`netease`、`spotify` 等，未命中表项回退为清洗后 `appId` |
| 同曲目多次播放 ID 表现 | 不存在 `external_id` | 同平台同播放器同曲目产生稳定一致 ID；不同播放时刻靠 `started_at` 区分，不影响 MusicMark 服务端去重逻辑 |
| GitHub Actions Android `releaseGithub` APK 签名 | `upload-release=false` 时每次生成 365 天随机签名证书 | 只要 Fork Secrets 配好 `ANDROID_KEYSTORE_*`，所有 CI 构建均使用同一固定签名证书 |
| 应用版本 | `449` (`4.49`) | `450` (`4.50`) |

---

### 验收用例与标准

1. **自动化单元测试与云端流水线（提交 `cb12c142`，`ubuntu-24.04`）**
   - `CI` 工作流 Run `#48948881058`：`completed / success`；`:composeApp:jvmTest` 与 `:composeApp:testAndroidHostTest` 均通过（纳入 `MusicMarkExternalIdTest` 与既有 `MusicMarkTest`、`AppExclusionPolicyTest`、`KeepAliveRebindPolicyTest`、`LyricsBroadcastMetadataResolverTest`、`TealTest`、`DesktopTests`）。
   - `Build binaries` 工作流 Run `#48948883235`（`run-tests=true`、`upload-release=false`）：全部 4 个作业通过——`Run unit tests`（4m20s）、`Build on ubuntu-24.04`（13m4s）、`Build on ubuntu-24.04-arm`（10m29s）、`Build on windows-2025-vs2026`（9m33s）。
   - 另注：前置提交 `2ac3b01e` 的首轮 Run `#48948426145` 曾精确捕获 `MusicMarkExternalIdTest.kt:172` 字段边界碰撞断言（43 个 JVM 测试中 42 通过 / 1 失败），随即在 `cb12c142` 改为长度前缀拼接 `len:text|` 修复后全绿通过。
2. **云端产物构建与签名一致性校验**
   - 已通过 GitHub REST API 将 `4.50` 产物下载至 `C:\Users\熊赫\Desktop\PanoScrobbler--MusicMark构建包`（均保留 `-4.50` 版本副本）：
     - `pano-scrobbler-android-universal.apk`（Artifact ID `16606022869`）：大小 `9,431,353` 字节；因 `releaseGithub` 启用 APK Signature Scheme v2（未启用 JAR v1 `META-INF` 签名），`keytool -printcert -jarfile` 仅检查 JAR v1 并提示未签名 jar，实际直接解析 APK Signing Block v2（`APK Sig Block 42` / ID `0x7109871a`）提取 X.509 证书校验：`Subject: CN=PanoScrobbler Personal Release, O=xiong071411, C=CN`，有效期 `2026-12-12 15:41:46Z` 至 `2054-04-29 15:41:46Z`，证书 `SHA256` 指纹为 `D3:FF:CB:C9:56:50:53:EC:16:A2:73:D8:78:72:D7:0E:97:7F:28:88:4F:49:3A:C4:46:64:22:BA:D5:CA:9F:F3`，与本地持久化密钥库逐字一致。
     - `pano-scrobbler-windows-x64.exe`（Artifact ID `16606033557`）：大小 `43,663,555` 字节；实测版本信息 `FileVersion=4.50`、`ProductVersion=4.50`。
3. **跨端实测验收路径（交付主人本地验证）**
   - Windows 桌面端使用 `QQMusic.exe` / 音流播放曲目并等待同步后，可在 MusicMark 数据库/接口中观察到 `external_id` 形如 `pano:windows:qqmusic:<16位hex>`、`pano:windows:musiver:<16位hex>`。
   - Android 端因本次首次从临时签名切换到永久固定签名，卸载旧版 `4.49` 后安装 `4.50` APK；此后 `4.51+` 起均直接覆盖安装验证保留全部数据与权限。

---

### 性能与功耗评估

- `MusicMarkExternalId.build()` 仅在构建上传 JSON 请求体前运行，单次执行仅涉及少量字符串小写化、正则清洗与一次约几十字节输入上的 `SHA-256` 摘要，无文件 I/O、无数据库查询、无阻塞主线程操作，对 `:bgScrobbler` 后台常驻服务与桌面端 Native Image（`MaxHeapSize=300M`）内存与功耗影响可忽略不计。
- `PLAYER_ALIASES` 为静态只读小型 `Map`，运行时无动态反射和注解处理器需求；GraalVM Native Image 下已验证可安全使用标准 JDK `java.security.MessageDigest`。

---

### 风险与回滚策略

- **风险评估**：
  1. **首次切签安装兼容性**：`v4.50` 是 Android 包从 CI 临时签名切换到永久固定签名的首版，因此从 `v4.49` 升级到 `v4.50` 仍需最后一次卸载重装；切换完成后，后续所有固定签名版本可直接覆盖升级。
  2. **密钥与隐私保护**：固定签名密码及 `.jks` 均保管于本机用户目录（Git 仓库外）及 GitHub Repository Secrets，不入仓不打印日志；`external_id` 仅对标题/艺人/专辑做单向截断哈希并附带播放器名，不携带用户账号与时间戳。
  3. **多平台与 R8/Native Image 影响**：覆盖 Android、Android TV（映射为 `android_tv`）、Windows（`windows`）及 Linux（`linux`）；`external_id` 属既有 `@Serializable MusicMarkListenRequest` String 字段，不新增未知反射风险。
- **回滚策略**：若需回退 `external_id` 上报，仅需还原 [MusicMarkApiClient.kt](file:///C:/Android/pano-scrobbler/composeApp/src/commonMain/kotlin/com/arn/scrobble/api/musicmark/MusicMarkApiClient.kt) 对 `MusicMarkExternalId.build(...)` 的调用或对本次提交执行 `git revert`。

---

### 版本信息与变更摘要

- **版本变更**：`449` (`4.49`) → `450` (`4.50` / `4.50 GH`)
- **分支与远端**：`feat/musicmark-exclude-limusic`（仅推送至个人 Fork `myfork`，不向 `origin` 推送）
- **核心摘要**：为 MusicMark 单条与批量上报增加平台/播放器可辨识的曲目级稳定 `external_id`（`pano:<os>:<player>:<trackHash16>`），并完成个人 Fork 永久 Android 发布密钥配置与 CI 自动复用，解决每次重构建换签名需卸载重装的问题。
