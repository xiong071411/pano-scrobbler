---
description: Pano Scrobbler 独立分支 AI 协作与工程规范
alwaysApply: true
---

# Pano Scrobbler 项目开发规则

称呼我为"主人"
永远使用简体中文回答问题

1. 【项目定位与开源合规】
   - 本仓库基于上游开源项目 `kawaiiDango/pano-scrobbler`（`GPL-3.0-or-later` 协议），当前处于个人独立二次开发分支。凡涉及对外分发编译产物或修改版代码，必须严格遵守 GPL-3.0 开源义务，保留原有版权与许可证声明（`LICENSE`）。
   - 项目采用 **Kotlin Multiplatform + Compose Multiplatform** 架构，覆盖 Android（手机、平板、Android TV、Chromebook）与桌面端（Windows、Linux）。核心共享代码位于 `:composeApp`，平台入口与变体位于 `:androidApp`、`:desktopApp`、`:extras-common`、`:extras-android`、`:extras-play`、`:extras-nonplay` 及 `:material-color-utilities`。
   - **环境与密钥红线**：`composeApp/build.gradle.kts` 的 `buildkonfig` 在配置阶段强制读取根目录 `local.properties` 中的 `lastfm.key`、`lastfm.secret`、`spotify.refreshToken`。严禁将 `local.properties`、签名证书（`*.jks`/`*.keystore`）、`google-services.json`、`Secrets.kt` 或任何账号凭据提交到 Git 仓库（参见 `.gitignore`）。

2. 【性能、功耗与后台进程红线】
   - Android 端 `NLService`（`NotificationListenerService`）与 `PlayingTrackEventReceiver`、`AutomationProvider` 运行在独立后台进程 `:bgScrobbler` 中（`foregroundServiceType="specialUse"`），长期监听系统活动媒体会话与通知，属于高敏感耗电与内存热路径；禁止在媒体回调、通知处理或 Compose 重组热路径中执行阻塞主线程的 I/O、高频查库或无节制唤醒。
   - 注意 Android 多进程边界（主进程 UI 与 `:bgScrobbler` 后台进程分离，参考 `composeApp/src/androidMain/AndroidManifest.xml`），跨进程状态共享与偏好/数据库访问必须留意并发与数据一致性。
   - 桌面端打包使用 GraalVM Native Image（`desktopApp/build.gradle.kts` 中默认限制 `-R:MaxHeapSize=300M`），新增依赖或后台常驻逻辑须控制内存占用与线程数量。

3. 【可维护性与上游对齐原则】
   - 本独立分支主要由 AI 辅助持续开发，写代码时必须优先保证后续可维护性与模块职责清晰。
   - 除非主人明确要求重构，尽量避免对上游现有文件做无意义的全文件重排或改名，以减小后续对照或合并上游 `origin/main` 变更时的冲突面。

4. 【改动前检查】
   - 修改代码前必须先查看相关文件、调用链、`expect/actual` 跨平台实现和现有 Kotlin/Compose 代码风格，避免凭空重写。
   - 若工作区已有未提交改动，禁止回滚或覆盖非本次任务相关内容；如果这些改动影响当前任务，应基于现状继续处理，只有在无法判断时才向主人确认。

5. 【技术变更说明规则】
   - 只要本次任务修改了代码、资源、配置、脚本、数据库结构或其他非纯文档内容，就必须同步撰写或更新技术变更说明；只有完全没有触碰代码及相关工程文件、仅修改文档内容时，才可以不写技术变更说明。
   - 撰写技术变更说明时要详细写出过往对话的所有修改内容，以方便后续问题排查。
   - 文档中必须包含一个标题（例如 `## 2026-11-28｜媒体监听规则增强 (TechChangeSpec_2026-11-28-Media-Listener-Rule)`），以及以下必需小节（可按需增补其他内容）：
     - `### 方案总览与实现要点`
     - `### 问题回溯与根因分析`
     - `### 受影响文件与关键点`
     - `### 行为变更明细`
     - `### 验收用例与标准`
     - `### 性能与功耗评估`
     - `### 风险与回滚策略`
     - `### 版本信息与变更摘要`（版本信息可从根目录 `version.txt` 与 `build.gradle.kts` 中的 `VER_CODE` / `VER_NAME` 计算逻辑读取）

6. 【技术变更说明归档规则】
   - 每个相对独立的功能、修复、重构批次，原则上都在 `开发文档/技术变更说明/<年份>年<月份>/` 下新建单独技术变更说明文件，不要长期把多轮无关修改堆进同一份大文档。
   - 只有同一批次尚未提交、仍在补充同一主题时，才允许继续更新同一份文件；更新时必须直接在每个小节标题下分段添加内容（例如 `### 方案总览与实现要点`、`### 问题回溯与根因分析` 等），严禁直接在文档底部追加流水账。

7. 【代码风格与模块边界】
   - 遵循 Kotlin 官方代码风格（`gradle.properties` 中 `kotlin.code.style=official`）及项目既有协程/Flow、Compose Multiplatform 和 `Kermit` 日志风格。
   - 职责拆分原则：
     - 平台无关的业务逻辑、API 客户端（`api/`）、正则与元数据处理（`edits/`、`utils/MetadataUtils`）、听歌队列与状态（`media/MediaListener.kt`、`media/ScrobbleQueue.kt`）、数据模型、ViewModel 与共享 Compose UI 优先放在 `composeApp/src/commonMain/kotlin/com/arn/scrobble/`。
     - Android 专属接入（`NLService.kt`、`SessListener.kt`、`widget/`、`work/`、`automation/`）放在 `composeApp/src/androidMain/` 或 `androidApp/`；`MainActivity.kt` 保持薄 Compose 宿主定位，不把业务逻辑堆入 Activity。
     - Windows / Linux 桌面端专属接入（`DesktopMediaListener.kt`、`main.kt`、托盘、原生库桥接）放在 `composeApp/src/jvmMain/` 与 `desktopApp/`。
     - Play 商店专有能力与 FOSS / 桌面能力差异继续隔离在 `extras-play`、`extras-nonplay`、`extras-common`、`extras-android`，禁止把专有闭源依赖引入 `commonMain`、desktop 或 `releaseGithub` 变体。
   - 异常处理要针对明确场景，禁止空 `catch`；需要降级时必须写清楚原因并保留必要日志（使用 `co.touchlab.kermit.Logger`）。

8. 【中文注释与编码规范】
   - 新增或修改的代码要配有详细、清晰、正确的中文注释，以便后续维护；注释应解释复杂逻辑、关键状态、跨平台差异、多进程边界与性能取舍，避免只重复代码字面含义。
   - 读写仓库文件（尤其是中文注释与文档）必须统一使用 UTF-8 编码，避免出现乱码。

9. 【跨平台隔离规则】
   - 修改 `commonMain` 共享代码时，必须明确评估对 **Android 手机/平板、Android TV、Windows、Linux** 的影响，不得把某单一平台或单一桌面环境的前提写死到共享逻辑中。
   - 需要平台特有能力时优先通过既有 `PlatformStuff`、`VariantStuff` 或 `expect/actual` 抽象分流；涉及 Android TV 排除项（如本地 CSV/JSONL、桌面 Discord RPC、环境识曲等）或 `:bgScrobbler` 后台进程限制时，必须在技术变更说明中写明影响平台范围。

10. 【本地编译与验证规则】
    - 本机当前主要作为代码修改与短时定点验证环境；允许在本机执行预计短时完成、与改动直接相关的定点 Gradle 测试或检查（例如 `:composeApp:jvmTest`、`:composeApp:testAndroidHostTest` 配合 `--tests` 指定测试类），详细构建说明参见 `instructions.md`。
    - 耗时较长的全量打包（如 `androidApp:assembleReleaseGithub`、`androidApp:assembleRelease`、`desktopApp:packageNativeImage`）默认不盲目在每次小改后重复跑；禁止无目的执行正式签名构建或发布上传任务。
    - 如果因缺少 `local.properties` 中的 API Key、缺少 JDK 25 / GraalVM CE 25 / `pano-native-components` 原生库或设备环境问题无法在本地跑通 Gradle，不得伪造测试结果，必须在技术变更说明与最终回复中如实说明未覆盖项、原因和建议补跑命令。

11. 【Gradle 本地验证串行规则】
    - 本项目使用 Gradle `9.9.2`（`jvmToolchain(25)`），且开启了 `org.gradle.configuration-cache=true` 与 `org.gradle.caching=true`。
    - 在 Windows 同一工作区内禁止并行启动多个 `gradlew` 进程，也不要同时并发触发多个 Gradle 命令，避免共享 `build/` 中间产物与配置缓存导致文件锁或假失败。需要运行多个 Gradle 任务时，应放在同一个 `.\gradlew.bat` 命令中串行执行。
    - 本机已将用户环境变量 `GRADLE_USER_HOME` 统一配置为 `C:\GradleHome`（纯英文路径），直接执行 `.\gradlew.bat ... --no-daemon` 即可，禁止另建 `C:\tmp\gradle-home` 或其他临时缓存目录。

12. 【数据库版本升级规则（Room 3）】
    - 本项目数据库为 `composeApp/src/commonMain/kotlin/com/arn/scrobble/db/PanoDb.kt`（基于 `androidx.room3`，当前版本 `21`，schema 导出目录为 `composeApp/schemas`）。
    - 每次升级 `PanoDb` 版本时，必须同步处理增量迁移：在 `Migrations.kt` 中配置 `AutoMigration` / `AutoMigrationSpec`，或在 `ManualMigrations.kt` 中编写显式 `Migration`（并在 `ManualMigrations.all` 注册），同时更新导出到 `composeApp/schemas` 的 schema JSON。禁止把正式升级路径改成破坏性重建（`fallbackToDestructiveMigration`）。

13. 【测试先行与回归保护】
    - 新增功能、行为修复或重构抽离时，默认必须同步补充与其风险匹配的自动化测试：
      - 平台无关逻辑、API 协议解析与重试/去重（使用 Ktor `MockEngine`，参见 `composeApp/src/commonTest/kotlin/com/arn/scrobble/api/teal/TealTest.kt`）、正则与标题清洗（参见 `RegexTest.kt`、`MaiTest.kt`）放入 `composeApp/src/commonTest`。
      - JVM / 桌面端相关格式化与逻辑放入 `composeApp/src/jvmTest`（参见 `DesktopTests.kt`）。
    - 仅 UI 纯视觉微调、纯文案修改或高度依赖真机通知权限/系统媒体会话/桌面原生钩子的场景可不新增自动化测试，但必须在技术变更说明中写明原因和实机/桌面手动验收路径。
    - 完整开发与测试流程详见 `开发文档/维护文档/开发流程规范.md`。

14. 【混淆、序列化与 Native Image 护栏】
    - Android 正式与 GitHub 发布包均启用了 R8 混淆与资源压缩（`androidApp/proguard-rules.pro`）；桌面端使用 GraalVM Native Image（依赖 `desktopApp/rechability-metadata/` 与 `desktopApp/proguard-rules-desktop.pro`）。
    - 修改涉及 `kotlinx.serialization`（`@Serializable`）、Ktor 客户端引擎、Room 3 实体/Migration、反射、AndroidManifest 组件/权限或桌面端原生库接口时，必须在变更说明中评估混淆与 GraalVM 可达性风险，并在有条件时补充相应保留规则或元数据。

15. 【Git 分支与提交规范】
    - 保持本地 `main` 分支干净对齐上游 `origin/main`。所有个人定制开发应在独立分支上进行，一个特性分支尽量只承载边界清晰的一组功能或修复。
    - 当前仓库 `origin` 指向原作者上游仓库 `https://github.com/kawaiiDango/pano-scrobbler.git`，**禁止向原项目仓库尝试推送**；如需备份或启用个人 CI，请先绑定您自己的 Fork 远程仓库。
    - 提交前必须先用 `git status --short` 和 `git diff` 复查当前变更，排除 `local.properties`、密钥、签名文件、临时日志和构建产物；提交标题使用简短中文概括核心变更（禁止“更新代码”“WIP”等空泛标题），细节写在提交正文；提交后必须复查 `git log -1` 和 `git status --short`。

16. 【Subagent 并行工作规则】
    - 面对跨平台模块梳理、大范围重构或测试体系建设时，可按文件或平台维度合理使用 Subagent 并行推进，但必须明确文件所有权，禁止多个写代码的 Subagent 同时修改同一文件或热点核心文件（如 `MediaListener.kt`、`NLService.kt`、`ScrobbleQueue.kt`、`PanoDb.kt`、`composeApp/build.gradle.kts`）。
    - 主 Agent 负责拆分任务、整合结果、复查 diff、运行验证、补齐技术变更说明与 Git 提交；已完成的 Subagent 应及时收口关闭。
