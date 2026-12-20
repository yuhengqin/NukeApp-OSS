# NukeApp-OSS 开发调试与热重载修复方案

**PJA110 连续热重载 10 次后，中间代加载器及其 DEX 已能自然回收。** 首代仍有外部强引用，ART 的 LinearAlloc 占用仍需跟踪。Release 保持关闭自动热重载。首次审查基线为 `dev` 的 `633b895`，自动连播、回收和恢复的真机验收记录见文末。

本方案保留 Gradle 增量构建、Robolectric、[nuke-dev](../tools/dev_device/README.md) 和 libxposed102 热重载。先保证真机数据可恢复、业务验证结果可信，再缩短修改代码到取得反馈的时间。

| 阶段 | 优先级 | 任务 | 完成条件 |
|---|---|---|---|
| 一、基础设施 | P0 | A01–A05 | 测试包身份一致，错误操作能被拦截，恢复失败可回滚 |
| 二、热重载 | P0 | B01–B03 | 正常业务运行时，能在同一进程验证新行为，失败时能明确诊断 |
| 三、真机自动化 | P1 | C01–C03 | 先补齐锁重入、LSPosed 日志读取和帧统计缺口，会话编排与固定场景按需推进 |
| 四、日常验证 | P1 | D01 | 历史问题可在本地回放，按变更范围选择验证方式 |

先完成前两阶段，再根据实测耗时安排后两阶段。暂不引入自研 Kotlin DEX 加载器、专用 MCP Server 或 Appium。

## 审查基线

在 PJA110、Android 13、抖音 40.7.0、LSPosed 2.2.3 的历史日志中，同一进程从第 1 代切换到第 2 代耗时 920 毫秒，复用了 2 个 Hook。两代都只启用了 `Init`，待适配查询分别为 227 和 5 个。[宿主注册逻辑](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/TikTokHostAdapter.kt)在有待适配查询时会提前返回。另一次正常启动记录中的 33 个激活项属于不同进程。

这次记录证明了初始化阶段能交接。完整业务恢复、当前页面继续工作以及从编译到取得验证结果的总耗时仍需实测。后续应以每轮实际配置和预期功能清单为准。

## 第一阶段　修复基础设施

### A01　统一构建身份

在[模块构建配置](../apps/module/build.gradle.kts)中将 `BUILD_ID` 统一设为 `moduleVersionName`，使其与 `versionName` 在默认构建和 `-Pnuke.versionName` 覆盖构建下保持一致；保留 `-Pnuke.versionCode`、`-Pnuke.versionName` 覆盖方式和 [ModulePackage](../apps/module/src/main/kotlin/io/github/nuke/oss/app/shared/activity/ModulePackage.kt) 的版本校验。基线测试构建曾出现 `versionName=0.1.2-hr2`、`BUILD_ID=1.0`，会导致资源访问被拒绝。

[DexResolver](../apps/module/src/main/kotlin/io/github/nuke/oss/app/shared/dex/DexResolver.kt) 的缓存键已包含查询名和 `query.version`，因此只需将 [TikTokHostAdapter](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/TikTokHostAdapter.kt) 的 `buildScope` 从 `buildId` 解耦，改为固定缓存格式版本与宿主 APK 标识（例如 `dex-v1|${apk.length()}|${apk.lastModified()}`），主进程和子进程共用同一规则。普通业务改动和版本覆盖应复用有效缓存，新增查询或递增 `query.version` 必须使受影响结果失效。首次切换到新 `buildScope` 会触发一次预期重新适配；同时核对 [EnvironmentInfo](../apps/module/src/main/kotlin/io/github/nuke/oss/app/shared/environment/EnvironmentInfo.kt) 等展示及测试断言是否受影响。验证默认构建和版本覆盖构建的清单、资源加载、设置入口、缓存命中及失效行为。

### A02　保证快照和设备恢复可回滚

改造[快照工具](../tools/dev_device/nuke_dev/snapshot.py)。除先删除原文件再解压外，当前代码还存在两处明确缺陷：一是 `_remote_hashes` 使用 `find ... -maxdepth 2 -type f`，会漏扫 `no_backup/nuke/` 下更深目录（如 `scripts/<id>/...`、`feature-files/...`）；二是恢复命令末尾的 `|| true` 会吞掉整条 `rm && tar && chown && restorecon` 链的错误码。改造时改为全递归哈希并去掉错误吞没，优先在隔离副本中验证以下步骤。

1. 记录目标设备、包名、版本、签名、原 APK、配置及缓存清单。检查备份可读、完整，确认原 APK 可以装回。
2. 恢复前校验备份所属设备、目标目录和文件范围，防止跨设备或错误路径恢复。确保恢复期间没有并发写入。
3. 解压到同一文件系统的独立暂存目录，逐项验证哈希、文件归属、权限和 SELinux 上下文。
4. 保留原目录，切换后再次核对。失败时回滚，回滚失败时保留可恢复副本并明确报告。
5. 原安装、配置及生效状态核对通过后，只清理本轮创建的文件、授权和端口映射。

覆盖空快照、损坏归档、空间不足、解压失败、USB 断连和进程中断。未完成恢复时保留本地记录，重连后先核对设备和实际状态，再继续恢复。

### A03　保护真机操作

统一[CLI](../tools/dev_device/nuke_dev/cli.py) 和[设备工具](../tools/dev_device/nuke_dev/device.py)的操作检查与设备锁。按文本或 ID 定位后，核对前台应用、实际目标控件的文字、描述和操作类型。目标不唯一、无法判断或前台切换时停止操作。坐标操作及 Maestro 流程同样要限定场景，避免误触点赞、关注、发送、删除或移除。

设备锁需覆盖冲突写操作和一致性快照（`install`、`snapshot backup/restore`、`ui` 写操作、`trace-frames`、`maestro`、`cleanup`）。因当前 `flock` 不可重入，同会话重入令牌不得仅凭环境变量放行，而应绑定设备序列号、持锁进程 PID 与会话随机数，并校验锁仍有效（优先通过继承文件描述符，或核对锁文件元数据与存活的祖先 PID），防止跨设备误用或父进程退出后令牌残留。同会话内的冲突写操作仍须串行；`server` 长时间提供夹具期间不持有全局独占设备锁，仅在配置和移除 `adb reverse` 时短时加锁并按端口登记，确保同会话可执行 UI 验证。

用模拟控件覆盖敏感标签、仅传 ID、选择器缺失、页面变化和错误应用。真机只验证允许的操作。清理命令只接受本轮登记的路径和端口，删除失败不得报告已清理。

### A04　修复 APK 安装预检

复用[正式 APK 检查](../tools/check_apks.py)中适用于单个模块包的校验，覆盖包名、签名、版本码、入口元数据、作用域和 DEX。兼容 R8 重命名，避免依赖 `GeneratedHookEntriesKt` 的明文类名。安装前确认可恢复性，安装后读取实际版本和签名。

用真实 Debug、R8 Release 包验证预检一致性。对错误包名、签名不匹配、入口缺失和无法恢复原版本的输入，在安装前明确拒绝。

### A05　补齐 Gradle 缓存输入

逐项对照[根构建脚本](../build.gradle.kts)和检查工具的实际读取范围：

- `checkBoundaries` 对应的 [check_boundaries.py](../tools/check_boundaries.py) 会读取 `apps/module/build.gradle.kts`、[apps/patcher/build.gradle.kts](../apps/patcher/build.gradle.kts)、各 `core/*/build.gradle.kts` 等构建文件，需补齐这些输入（并核对 [lspatch.lock.json](../apps/patcher/lspatch.lock.json) 等被校验资源）。
- `checkSplitBoundaries` 当前错误声明了 `tools/check_boundaries.py`，而 [test_split_boundaries.py](../tools/test_split_boundaries.py) 实际导入的是 [check_apks.py](../tools/check_apks.py)，需修正该输入。
- 覆盖脚本、配置、资源、依赖锁和影响结果的构建参数。

在隔离工作树验证无变化时能复用缓存，逐类修改输入后相关检查会重新执行，恢复后结果一致。保留同一工作树内的 Gradle 串行锁及构建内部的并行执行。

## 第二阶段　完善 libxposed102 热重载

### B01　管理运行时交接与资源释放

以 [Libxposed102Entry](../core/loader/src/main/kotlin/io/github/nuke/oss/loader/libxposed102/Libxposed102Entry.kt)、[RuntimeAssembly](../apps/module/src/main/kotlin/io/github/nuke/oss/assembly/RuntimeAssembly.kt) 和 [DefaultHookService](../core/runtime/src/main/kotlin/io/github/nuke/oss/hook/runtime/DefaultHookService.kt) 为主要检查点。

1. **交接前置门禁与拒绝后降级边界**：在 `onHotReloading` 修改 `reloadingOut`、调用 `backend?.prepareHotReload()` 或 `session?.close()` **之前**，按以下顺序执行：
   - 暂停接收新的阻塞型任务（防止检查通过到关闭之间启动新任务）；
   - 检查运行中任务（[HostInit](../apps/module/src/main/kotlin/io/github/nuke/oss/app/shared/init/HostInit.kt) / [ManualRescan](../apps/module/src/main/kotlin/io/github/nuke/oss/app/shared/init/ManualRescan.kt) 的 Dex 扫描、[AndroidMediaFiles](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/injector/AndroidMediaFiles.kt) 的下载写入、[McpServer](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/McpServer.kt) 活跃请求等）及交接前置条件；
   - 若不满足：恢复任务接收，保持 `reloadingOut` 与 Hook 句柄不变，返回 `false` 拒绝重载；**同时检测已安装 APK 版本兼容性**——若磁盘 APK 的 `versionName` 已与旧运行时 `buildId` 不一致，[ModulePackage](../apps/module/src/main/kotlin/io/github/nuke/oss/app/shared/activity/ModulePackage.kt) 会按设计拒绝跨版本资源加载，旧运行时虽能保住进行中任务和既有 Hook，但设置入口、按钮、提示等资源功能会处于降级状态，须明确上报“已拒绝且待后续重载或冷启动恢复”，不得假称旧运行时完全无损；
   - 若满足：再进入 `reloadingOut`、`prepareHotReload()` 与旧代资源释放；若释放超时或失败，不得继续交接或假设还能回滚旧代，明确进入 `RESTART_REQUIRED` 失败诊断。补测“APK 已更新但重载被拒绝”（覆盖同版本与 `versionName` 不一致两种场景）。
2. **主线程同步清理与线程存活检查**：统一规定所有 `FeatureScope` 持有的 UI/View 清理必须在主线程同步完成并确认结果后，`onHotReloading` 才能返回 `true`（主线程直接执行，非主线程通过有界屏障等待并使旧代排队回调失效，避免与主线程 Hook 回调死锁）。重点覆盖已核实的异步清理组件：[AndroidOpacityScreen](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/injector/AndroidOpacityScreen.kt)、[AndroidCleanScreen](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/injector/AndroidCleanScreen.kt)、[AutoPlayButtonView](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/injector/AutoPlayButtonView.kt)（`AndroidAutoPlayButton`）、[SaveStickers](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/SaveStickers.kt)、[AndroidCommentPanelStyle](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/injector/AndroidCommentPanelStyle.kt)、[AndroidLocationLabels](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/injector/AndroidLocationLabels.kt) 与 [AndroidTabMenu](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/injector/AndroidTabMenu.kt) 等。
   - 随会话关闭 `TikTokHostAdapter.diagnosticsWorker`，并对 [McpServer](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/McpServer.kt) worker、`NukeInit`、`nuke-media`、[AndroidFilePicker](../apps/module/src/main/kotlin/io/github/nuke/oss/app/shared/activity/AndroidFilePicker.kt) 的 `nuke-file-picker` 与聊天后台线程建立停止与超时后 `isAlive` 存活检查；任一后台线程或原生回调超时仍存活时不得声明清理完成，应中止重载并报告 `RESTART_REQUIRED`。
3. **QuickJS 生命周期与关闭确认**
   - 由宿主运行时会话持有 [ScriptEngine](../core/script/src/main/kotlin/io/github/nuke/oss/script/ScriptEngine.kt)。即使没有启用脚本，引擎也会启动 `nuke-script-watchdog`。宿主会话关闭或脚本运行时初始化失败时释放引擎。单个脚本停用或失败时只关闭对应的脚本会话。
   - 交接前暂停接收新脚本，追踪已经开始启动的会话。前置检查拒绝交接时恢复接收。
   - [ScriptSession.stop()](../core/script/src/main/kotlin/io/github/nuke/oss/script/ScriptSession.kt) 启动 `nuke-script-close` 后就会调用 `listener.stopped()`，引擎随即可能从活动列表移除该会话。单独追踪尚未完成的关闭任务，覆盖主动停用、脚本异常和 watchdog 超时。重复关闭同一会话时复用原有关闭结果。
   - 保留异步释放，避免脚本线程等待自身退出。热重载时在统一时限内确认定时器已取消、脚本持有的 Hook 和 JNI 引用已释放、`quickJs.close()` 成功，且脚本执行线程、关闭线程和 watchdog 均已退出。将关闭异常传回交接方。释放失败或超时须报告 `RESTART_REQUIRED`，禁止继续交接。
   - 在 [ScriptSessionTest](../core/script/src/test/kotlin/io/github/nuke/oss/script/ScriptSessionTest.kt) 和 [ScriptRuntimeTest](../apps/module/src/test/kotlin/io/github/nuke/oss/app/shared/script/ScriptRuntimeTest.kt) 中覆盖无脚本、启动与关闭并发、重复关闭、关闭异常和超时。模拟停止通知已发出但 QuickJS 尚未释放，断言此时不能报告交接就绪。
4. **交接配对**：保持进行中调用的订阅快照和前后回调配对。新代只接管匹配的句柄，清理未接管项，防止重复注册和旧 ClassLoader 残留。
5. **失败诊断**：交接后若无法初始化或恢复，报告具体失败阶段及是否需要冷启动。旧代已经关闭时不得假设还能回滚到该实例。

参考 [libxposed API 102 生命周期约定](https://libxposed.github.io/api/io/github/libxposed/api/XposedModuleInterface.html)。单个 Hook 的原子替换不能保证所有业务同时恢复。

**构建范围与边界合规路径**　Debug 开启自动热重载，Release 在完整验收前暂时关闭。因 [AGENTS.md](../AGENTS.md) 与 [check_boundaries.py](../tools/check_boundaries.py) 禁止自定义或生成 Java resources 目录，采用 AGP 默认源集覆盖：将 [module.prop](../apps/module/src/main/resources/META-INF/xposed/module.prop) 改为 `autoHotReload=false`，新增 `apps/module/src/debug/resources/META-INF/xposed/module.prop` 覆盖为 `autoHotReload=true`；同步更新 [check_apks.py](../tools/check_apks.py)（当前逐字节比对 `src/main/resources` 并硬编码 `autoHotReload=true`）与[根构建脚本](../build.gradle.kts)输入，使其按 Debug/Release 分别校验；并在 [LoaderProfile](../core/loader/src/main/kotlin/io/github/nuke/oss/loader/LoaderProfile.kt) 中增加构建期开关供 `Libxposed102Entry.onHotReloading` 兜底。修补器的 [PatchInputs.kt](../apps/patcher/src/main/kotlin/io/github/nuke/oss/patcher/patch/PatchInputs.kt) 已同时接受 `autoHotReload=true` 与 `false`。XP82 和 Zygisk 保持现状，LSPatch 单独验证，Release 是否开启留待真机验收后决定。

### B02　恢复当前宿主状态（分层收口）

框架不会自动重放所有启动事件。为避免高耦合私有反射导致版本脆性，获取当前 Activity 优先采用公开 API，并将功能恢复明确划分为以下类别：

- **当前 Activity 获取**：Android 10（API 29）及以上在主线程优先调用公开的 [WindowInspector.getGlobalWindowViews()](https://developer.android.com/reference/android/view/inspector/WindowInspector) 获取窗口候选，按窗口焦点、已挂载状态、Activity 生命周期（非 finishing/destroyed）和宿主包名归属校验，妥善处理多 Activity 同时 resumed 的情况。API 27–28 或无法可靠识别唯一焦点宿主 Activity 时，不猜测内部私有字段，退回等待下一次 `callActivityOnResume`，并明确标记 `ResumedActivity` 尚未恢复。
- **不做硬反射边界**：事件驱动功能（自动连播、[净屏](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/CleanMode.kt)、评论区）和构造触发功能（如右栏按钮）不为热重载强行反射抖音内部 ViewPager/Player 私有字段。注意 `CleanMode` 依赖 `events.onPlayback(onPlay = ...)` 触发，即使取得当前 Activity 也不会对正在播放的视频立即重新进入净屏；右栏按钮依赖视图构造函数，切换作品可能复用已有控件，因此不能保证切作品就一定重建按钮。

| 功能 | 分层 | 恢复或确认边界 |
|---|---|---|
| 前后台与弹窗 / 脚本 UI | 立即恢复 | 基于 `WindowInspector` 获取唯一焦点宿主 Activity 时立即恢复；无法识别时标记未恢复并等待 `onResume` |
| 透明度 | 立即恢复 | 基于同步获取的 Activity 重建绑定；旧代清理已在交接前主线程同步完成，防止覆盖新代或误记宿主原值 |
| 下载 | 门禁保护 | 写入及取消状态由 B01 前置门禁保护；有活跃写入时拒绝重载并保留当前任务 |
| 自动连播 | 事件驱动 | 可选评估通过 `savedInstanceState`（仅 boot JDK `Map<String, String>`）透传轻量标量，不做播放器私有反射；确保无重复翻页和过期定时器 |
| 净屏 | 事件驱动 | 旧代须在交接前主线程同步还原控件和状态栏；新代在下一次播放事件或评估后的播放状态确认后恢复 |
| 评论区 | 事件驱动 | 保证主题与样式钩子幂等切换无泄漏；已打开列表不强制反射重绘，重开或复用时生效 |
| 右栏按钮 | 构造触发 | 依赖 [KeepAutoPlayOn](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/KeepAutoPlayOn.kt) 等构造函数；切换作品可能复用已有控件，仅保证旧代同步移除、不重复挂载，并在新视图构造或页面重建时生效 |

### B03　区分重载结果

当前入口在 `BootstrapResult.Ignored` 时也可能记录 `hot_reloaded`。新结果应包含进程、代次、交接阶段、预期与实际激活项差异、待适配数量及失败原因。由运行时报告自身状态，测试工具核对可观察的业务结果。

| 拟议状态 | 判定条件 |
|---|---|
| `SUCCESS` | 新运行时已启动，预期功能恢复，目标行为通过断言 |
| `PENDING_ADAPTATION` | 仍有查询待适配，当前只完成初始化 |
| `PARTIAL` | 运行时已启动，部分预期功能未恢复 |
| `REJECTED` | 交接前条件不满足，重载被拒绝 |
| `FAILED` | 交接或初始化失败，记录失败阶段 |
| `RESTART_REQUIRED` | 当前进程无法恢复，需要冷启动 |

只有 `SUCCESS` 计入成功次数。缺少必要观测数据时标为未验证。补测关闭异常、启动被忽略、待适配、重复交接、句柄替换失败及正在执行的回调。

## 第三阶段　完善真机自动化（按需演进）

先补齐现有 `tools/dev_device` 的明确缺口，暂缓重写整套有状态编排框架；待前两阶段按实际启用的预期功能清单完成 10 次连续热重载验证后，再按实际高频痛点决定是否扩展会话与固定业务场景命令。

### C01　优先补齐设备锁与 LSPosed 日志读取

沿用现有 Python、ADB、UIAutomator2 和 Maestro。第一批必补：

- 同台设备的写操作和一致性快照共用可重入独占锁（见 A03），避免会话内嵌套加锁自锁。
- `nuke-dev watch` 增加 `--source lsposed`（与标准 logcat 分开），仅在已有授权时对 `/data/adb/lspd/log/modules_*.log` 做有界读取，按本轮时间、进程与代次过滤并处理日志轮转；同步更新 [nuke-dev 说明](../tools/dev_device/README.md) 中的 `runtime_ready` 示例。
- 通过条件等待和超时控制取代反复查询。区分操作失败、断连、超时、缺样本和断言失败。每轮只输出脱敏摘要及证据路径。
- [frames.py](../tools/dev_device/nuke_dev/frames.py) 在采集失败或有效帧数为 0 时返回非零退出码并标为无效，不得按零卡顿成功返回（详情见 C03）。

**后续按需演进**　以下有状态编排 CLI 为可选扩展，不在第一、二阶段阻塞范围内：

```bash
nuke-dev session start
nuke-dev session status
nuke-dev deploy
nuke-dev reload
nuke-dev watch --source lsposed --match runtime_ready --timeout 15
nuke-dev test playback
nuke-dev test opacity
nuke-dev test comment
nuke-dev test download
nuke-dev session restore
nuke-dev report
```

### C02　按需沉淀业务测试场景

以下场景在完成真机热重载验收后，按维护成本与回归频率逐步脚本化，不要求一次性全部建成：

| 场景 | 自动断言 |
|---|---|
| `playback` | 正常结束只翻一页，回拖、暂停、评论或后台时不误翻，覆盖倍速和拖到片尾 |
| `opacity` | 不透明度组合、控件复用、净屏进入及退出、宿主值恢复 |
| `comment` | 页面开合、主题切换、列表复用和输入框样式 |
| `download` | 文件类型和内容、容量边界、并发取消、重试、目录授权和残留清理 |
| `settings` | 保存、取消、清空、隔离配置重启读回和跨进程一致性 |
| `reload` | 代次变化、预期功能恢复、重复 Hook 和旧资源残留 |

每个场景记录前置条件、受控样本或真实入口、预期、实测及恢复结果。真实样本缺失时单列，保留受控测试的独立结论。

### C03　完善性能与验收报告

保留 [gfxinfo 解析和 Perfetto 采集](../tools/dev_device/nuke_dev/frames.py)。按表头解析帧时长，固定 16.67 毫秒只作为独立参考指标。优先使用 [FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline) 的实际帧时限判断卡顿，区分 60、90、120 Hz 和动态刷新率。采集失败或没有有效帧时报告无效并返回非零状态，不能按零卡顿处理。

分别记录构建、安装、框架交接、业务恢复及场景断言耗时，另记录端到端耗时。附上样本量、帧时长分位数、内存、线程数量及连续重载后的变化，避免将并行阶段耗时重复相加。

## 第四阶段　缩短日常验证周期

### D01　事件回放与验证选择

复用 [FakeHookBackend](../core/runtime/src/testFixtures/kotlin/io/github/nuke/oss/hook/testing/FakeHookBackend.kt)、[HookHarness](../apps/module/src/test/kotlin/io/github/nuke/oss/app/tiktok/HookHarness.kt)、[播放回归测试](../apps/module/src/test/kotlin/io/github/nuke/oss/app/tiktok/FeedEventFeaturesTest.kt) 和 Robolectric。把真机发现的问题转成可重复的脱敏事件序列，只保存必要的相对时间、状态及匿名对象关系。例如回放接近片尾、回拖、迟到结束事件，断言翻页次数为零。

实施时将验证选择同步到项目 [AGENTS.md](../AGENTS.md)，保持 `CLAUDE.md` 的相对符号链接。

| 改动 | 优先验证 |
|---|---|
| 普通业务判断、历史播放异常 | 定向 JVM 测试和事件回放 |
| Android View、Window、Dialog | Robolectric 回归，宿主交互再做真机验证 |
| Hook 业务逻辑 | 增量 Debug 构建、热重载和真机行为对照 |
| 配置持久化 | 隔离配置、冷启动和跨进程读回 |
| Dex 查询 | 适配扫描、缓存失效及真实目标绑定 |
| Loader、JNI、入口、依赖、构建或交付边界 | 按项目要求执行完整构建、产物检查和对应环境验收 |

## 最终验收

优先使用 PJA110。执行前重新确认设备、宿主和框架版本、原 APK、原配置、已有授权与恢复条件。用同一组场景对比修复前后结果。

- [x] 正常业务已激活且适配完成后，连续热重载 10 次。每轮按实际配置比对预期与实际激活功能清单，记录进程 PID、代次、实际状态和可观察的新行为。
- [ ] 按 B02 分类边界验证：立即恢复类（依赖 `ResumedActivity` 的前后台、透明度、弹窗与脚本 UI）在当轮当前页面验证；事件驱动类（自动连播、净屏、评论区）在对应播放、切换作品或重开面板事件后验证；构造触发类（右栏按钮等）在触发视图重建或新构造实例后验证（不得将复用视图未触发构造误判为已恢复）；有活跃下载任务时热重载在销毁旧代前被拒绝。缺少可观察行为证据的功能标为未验证，不计入通过。
- [x] B02 自动连播专项。在新代收到新作品事件后观察普通视频自然片尾，核对模块调用、实际页码和作品变化，并做关闭对照。
- [x] 连续 10 轮核对 Hook 替换、设置页单次恢复、已追踪线程和旧代回调，未见重复动作或旧任务残留。第 2–10 代加载器和对应 DEX 自然回收。
- [ ] 完全回收与长期内存稳定性。首代加载器仍被外部表持有，LinearAlloc 和总 PSS 仍需独立评估。
- [x] 在连续重载中使用带定时器的受控脚本。每轮按代次确认旧代 watchdog、脚本执行线程和关闭线程均已退出，旧代回调不再触发，同一测试事件仅由新代处理一次。
- [x] 验证初始化失败、配置不兼容、重载被拒绝（含 APK 已更新但 `versionName` 与旧代不一致时的降级报告）和冷启动恢复，确认工具不会误报成功。
- [x] 原 APK 与配置（全递归路径）逐项核对 SHA-256，确认原功能恢复。无真实社交操作、无无关数据修改，本轮临时产物和授权均已清理。
- [x] 最终 `verifyRelease` 通过，分别报告 JVM、Robolectric、构建、APK 检查、安装和真机结果。未覆盖的入口、设备或样本明确列出。

### 2026-12-20 验收记录

设备为 PJA110、Android 13、抖音 40.7.0、LSPosed 2.2.3。本次执行结果及本地复查材料位于 Git 忽略目录 `artifacts/workflow-repair/`。

| 项目 | 实测结果 |
|---|---|
| A01–A05 | 版本覆盖包与默认 Debug、R8 Release 的预检通过，227 项首次重新适配后跨模块版本复用，对 Gradle 输入的隔离修改触发重新校验。真机递归恢复及模拟损坏、断连等失败检查通过。 |
| B01–B03 | 最终包在同一主进程连续重载 10 次，代次 2–11 且每轮预期和实际均为 39 项，每轮复用 78 个 Hook，替换失败为 0。受控脚本 UI、定时器、单次恢复事件及设置入口均通过。实际设置页占用、MCP 活跃请求和本地受控媒体传输均能拒绝交接，下载任务在拒绝后继续至预期的格式失败、清理临时文件。 |
| B02 | 透明度在同一 View 实例恢复，净屏在播放与暂停后正确切换，评论列表父容器透明，切换作品后的新右栏实例生成连播按钮。自动连播自然片尾缺少有效单次翻页观测，播放回退与迟到事件的 JVM 回归测试通过。 |
| C01/C03 | 同会话夹具服务返回 HTTP 200 并清理 reverse，与嵌套设备操作同时使用成功。Perfetto 匹配到 1,244 帧，实际时限超出 15 帧，P95 为 10.57 毫秒。 |
| D01 | 验证选择已同步到 AGENTS.md，复用播放事件回放测试。最终 JVM/Android 单元测试含 Robolectric 共 1,168 项通过，dev-device 合同测试 19 项通过，`verifyRelease` 通过。 |
| 恢复 | 原 0.1.2（versionCode 6）APK 和 5 个状态文件在启动前后逐项一致，原 33 项激活功能恢复，测试脚本、目录和端口映射均已清理。 |

最终 10 轮旧脚本、I/O、watchdog、MCP 等已追踪线程无残留，模块设置工作线程也在单独的真机交接中退出。宿主总 PSS 从 1,060,105 KiB 增至 2,107,904 KiB，线程数从 294 增至 425，同时保留了 10 个旧 APK 映射。模块 ClassLoader 的完全回收及长期内存稳定性待进一步定位。此阶段还没有在真实设备上切换 XP82/Zygisk 或安装并运行 LSPatch 改包目标，LSPatch 的真实 Android ART 打包、签名和内嵌校验已通过。

### 2026-12-20 连续重载与自然片尾复验

沿用上次的 PJA110、Android 13、抖音 40.7.0 和 LSPosed 2.2.3。以下文件均位于本地忽略目录 `artifacts/reload-acceptance/`。上次的 `workflow-repair` 记录保留为历史基线。

#### 连续重载

用 `dumpsys meminfo --local` 采集宿主总 PSS 和分项，用 `/proc/<pid>/smaps` 分开统计匿名 DEX、LinearAlloc 和已删除的模块 APK。每组固定 PID，不强制 GC。弱引用同时观察旧加载器和无业务引用的普通对象，记录 ART 自然 GC 次数。

| 对照 | 实测结果 |
|---|---|
| 只进出设置页 5 次，不安装 APK | 旧包和新包的 DEX PSS 分别保持在 63,560 和 46,108 KiB。新包宿主总 PSS 从 1,381,561 增到 1,686,563 KiB，线程从 344 增到 419，原生堆、Java 堆和图形内存均有变化。总量受宿主播放、页面和系统分配影响。见 `base.jsonl`、`final.jsonl`。 |
| 同体积诊断包，完整业务与跳过业务初始化各重载 4 次 | 两组 DEX PSS 均从 63,568 增至 314,976 KiB。约 32 秒后两组 4 个旧加载器都还在，普通对象均已回收。完整组前 3 代的入口、会话、引导和后端对象均已回收，第 4 代仍可见。旧 APK 映射分别为 4 份（8,248 KiB）和 0 份。见 `full.jsonl`、`empty.jsonl`、`control.diff`。 |
| 最小 Java 入口，仅交接 JDK 数据和弱引用 | 不启动模块业务、Hook、JNI 或脚本。5 次重载后第 2 代已回收，另 4 个旧加载器仍在，DEX PSS 从 46,080 增至 227,536 KiB，旧 APK 映射始终为 0。见 `Libxposed102Entry.java`、`bare.jsonl`。 |
| 最小 Java 入口加一个直接放行的 `callActivityOnResume` Hook | 连续 6 次各接收并替换 1 个句柄。第 2 代的入口、回调和加载器均被回收，第 1 代入口和回调已回收而加载器仍在。最后 5 个旧加载器可见，最近 3 代的普通对照对象也仍在。DEX PSS 从 46,084 增至 251,464 KiB，旧 APK 映射始终为 0。见 `single.java`、`single.jsonl`。 |

复现时在隔离工作树分别构建同签名、同版本码的 A/B 包，交替覆盖安装。完整诊断组和空业务组用相同的 `control.diff`，由版本名选择分支。最小入口组在独立测试包中将现代入口替换成对应的 Java 文件，保留其余 DEX 载荷。各诊断组交接的观测表只含 JDK 容器、标量和弱引用。Java 入口只在交接时采样，最后一个旧代可能尚未来得及回收。单 Hook 探针初版缺少正式入口的重复初始化保护，预跑出现两个同目标句柄，见 `one.log`、`forward.log`。只统计有保护且各轮只有一个句柄的对照。诊断组不计入业务验收。

项目可控部分是每代重复加载的代码量。`1e9fa93` 只在 Debug 打包完整的 Phosphor Regular 图标族，删除未使用的五组样式。真机包原始 DEX 从 64,299,572 降至 46,421,548 字节。旧包 5 轮与新包 10 轮的 DEX PSS 增量中位数分别为 62,844 和 45,392 KiB，减少 27.8%。旧包触发新增的 APK 检查，新包通过。第 16 代实际打开模块设置并核对搜索、关闭和播放控制等入口，见 `check-icons.log`。

正式复验使用无诊断插桩的 Debug 包和带定时器的受控脚本。预跑第 5 轮遇到额外页面切换，断言失败保留在 `final.jsonl` 和 `recheck5.json`，未计入通过。回到主页面后沿用该进程，从第 6 代开始重新连续记录 10 次交接。每轮 39 项预期与激活清单一致，待适配 0 项，复用 81 个 Hook、淘汰 1 个、替换失败 0 次。脚本 UI、定时器、单次设置页恢复和宿主设置入口均通过。旧执行线程、watchdog、I/O 和 MCP 等已追踪线程退出，未观察到旧代迟到回调。第 12 代缺少 LSPosed 就绪日志，使用同 PID、构建和代次的 Debug 运行时记录及实际业务断言核验，未计入框架耗时样本。

| 观测点 | 总 PSS (KiB) | DEX (KiB) | LinearAlloc (KiB) | 旧 APK 份数 / PSS (KiB) | 旧加载器 | 线程 | 累计 GC |
|---|---:|---:|---:|---:|---:|---:|---:|
| 第 6 代 | 1,987,640 | 273,068 | 73,080 | 5 / 9,576 | 5 | 417 | 11 |
| 第 16 代 | 2,327,576 | 726,388 | 118,400 | 15 / 28,682 | 15 | 420 | 20 |
| 再观察约 127 秒 | 2,336,886 | 726,388 | 118,484 | 15 / 28,682 | 15 | 414 | 21 |

逐轮原始记录见 `series.jsonl`，汇总见 `summary.json`、`lsposed.json`。最后仍可见第 15 代的脚本执行器和普通对照对象，第 1–14 代的两类对象均已回收。仅靠模块任务退出无法保证框架交接后的类卸载。最小入口也能复现部分滞留，当前证据不足以确定每个加载器的强引用来源或区分 LSPosed 与 ART 的具体责任。长期内存稳定性仍未通过。

#### 自动连播自然片尾

两次独立真机运行分别在裁剪前后使用仅增加观测的临时 Debug 包，均从第 1 代同进程重载到第 2 代。采用模块方案，等新代收到作品切换与播放事件之后才取样。按本次运行内的匿名编号关联普通视频、播放器完成状态 7、模块调用、同一分页视图回调、调用返回时的实际页码及适配器作品，继续检查 3 秒新作品进度。排除有触摸、跳播、暂停干扰、后台切换、进度缺口或多次翻页的窗口。

| 时间线 | 开启连播 | 通过右栏关闭连播 |
|---|---|---|
| `timeline-24143.json` | 12,300、39,682、15,000、22,081 毫秒共 4 条，页码 3→4→5→6 和 7→8 | 13,466 毫秒，页码 12、作品 13 不变，进度从 12,929 回到 670 毫秒 |
| `timeline-21052.json` | 42,167、17,275 毫秒共 2 条，页码 3→4→5 | 25,641 毫秒，页码 7、作品 8 不变，进度从 25,190 回到 808 毫秒 |

6 次开启样本均为一次自然结束、一次模块调用、实际前进一页且作品变化。以裁剪后的首条为例，最后一次进度为 41,444 / 42,167 毫秒。自然结束后 14 毫秒模块调用翻页，44 毫秒时同一视图已从第 3 页作品 4 切至第 4 页作品 5，首条新进度为 717 毫秒。两个关闭样本都没有模块翻页调用，原作品在原页循环。原始脱敏日志为 `play-24143.log`、`play-21052.log`，观测差异与筛选脚本见 `play.diff`、`trace.diff` 和 `verify_play.py`。本轮没有改动播放逻辑，也未验证在交接前已经开始播放且之后未切换的作品。

#### 构建与恢复

`verifyRelease` 通过。JVM/Android 单元测试 1,168 项通过，失败、错误、跳过均为 0，含 3 项 Robolectric、24 项播放事件测试。设备工具 19 项、拆包边界 6 项、脚本 SDK 9 项、Zygisk 安装器本地场景 8 项均通过。未变更的 Rust 检查复用了 Gradle 结果。两款应用的 Debug 和 R8 Release 签名及 APK 检查通过，模块三入口、框架桩隔离、Zygisk 载荷完整，Release 的 `autoHotReload=false`。本次真机仅验证 libxposed102，未切换 XP82、Zygisk 或运行改包目标。见 `verified.log`、`verifyRelease.log`、`tests.json`、`apk.json`、`debug.json` 和 `release.json`。

本轮独立备份的原 APK（0.1.2，versionCode 6）与 5 个状态文件已恢复。原宿主启动前后均通过 APK 和递归目录核对，文件摘要、属主、权限与 SELinux 标签一致。原 33 项激活功能清单完全匹配，测试脚本和设备临时目录已清理，未留下 reverse 映射。见 `diff-initial.json` 和 `restore.jsonl`。

### 2026-12-20 旧加载器引用链和 DEX 回收

本轮从 `dev` 的 `90936c5` 开始。独立备份、构建、探针、脱敏路径及逐轮数据均在本机忽略目录 `artifacts/reload-roots/`。前两轮记录保留作对照。

#### 真机版本与框架交接

PJA110，Android 13（API 33，`T.13f1d55_1-22d2d`），抖音 40.7.0（400701），ART APEX 339990000。Zygisk 加载的是 [LSPosed 官方 v2.2.3](https://github.com/LSPosed/LSPosed/releases/tag/v2.2.3)（7982）。设备上的 `framework.dex`、`daemon.apk` 和 arm64 Zygisk 库与发行包三项 SHA-256 逐一相同。框架 DEX 为 `8841c7bf6ae4cc09d48774118ac91c59b909617b86f184171eb0327a7cf3b404`。见 `env.txt`、`release-hashes.txt` 和 `release-archive.sha256`。

[LSPosed 的说明](https://github.com/LSPosed/LSPosed/blob/docs/NOTICE)确认 2.x 核心仓库未公开。公开的 [1.9.2 入口](https://github.com/LSPosed/LSPosed/blob/v1.9.2/core/src/main/java/org/lsposed/lspd/impl/LSPosedContext.java#L79-L117)用集合保存模块，无法解释 7982 的交接。以下结合 [libxposed 102.0.0 的回调契约](https://github.com/libxposed/api/blob/102.0.0/api/src/main/java/io/github/libxposed/api/XposedModuleInterface.java#L237-L299)、[句柄替换契约](https://github.com/libxposed/api/blob/102.0.0/api/src/main/java/io/github/libxposed/api/XposedInterface.java#L313-L328)和匹配的发行二进制。可用 `dexdump -d framework.dex` 按 `z0.d(Lx1;Lx0;)Ly0;` 方法内十六进制指令偏移复核成功路径。

1. `x0.a` 暂持旧模块。框架在 `015a` 调用旧入口，接受后冻结旧代，`01a5` 读取 HookBridge 回调表，`01cd` 从 `z0.l` 按键和值移除旧注册。
2. `02b6` 调用 `p1.b`，以系统加载器为父，通过 `BaseDexClassLoader` 的 ByteBuffer 数组构造新加载器。新 `z0` 在 `0363` 创建，`0381` 保存绑定到新代的旧 Hook 句柄。替换经 `a0.replaceHook → t0.d` 更新回调快照并清掉原句柄的回调引用。未复用项经 `a0.unhook → l.b` 移除。
3. `03f2` 注册新入口，`03f7` 调用新代，`03fa` 清空 `x0.a`。成功路径在 `0543` 登记新代，随后旧 `z0.e()` 清空入口集合和附属表。堆中 `JNI_GLOBAL e1 → 框架加载器 → Class<z0>.l → z0.d / z0.e` 通向当前加载器和入口。未见这条表或 QuickJS 全局引用持有第 2–4 代。API 不承诺立即卸载，也不主动卸载原生库。

#### 从根到具体旧代

诊断组都保留整包 DEX，每组在独立进程交替覆盖安装 A/B 共 4 次。临时 `RootProbe.generation` 静态整数字段在堆中标识对应的加载器。先记录自然采样，再单独请求 3 次 GC 和终结、执行一次堆转储。表中“诊断后”取转储完成后的样本，包含转储自身引发的 GC。探针和主动 GC 只存在于诊断包。

| 组别及证据文件前缀 | 初始 DEX (KiB) | 第 5 代自然采样 (KiB) | 诊断后 DEX (KiB) | 诊断后存活旧代 | 旧 APK 份数 |
|---|---:|---:|---:|---|---:|
| 最小 Java 入口 `java` | 46,084 | 182,188 | 91,452 | 1 | 0 |
| Kotlin 入口跳过业务 `empty` | 46,116 | 91,516 | 91,516 | 1 | 0 |
| 原完整业务 `full` | 46,116 | 227,716 | 227,716 | 1、2、3、4 | 4 |
| 仅清理 dx `fixed` | 46,116 | 226,468 | 223,972 | 1 | 1 |
| 再修正线程池 `pools` | 46,124 | 136,940 | 91,532 | 1 | 1 |

本地解析器从 HPROF 的 GC 根正向搜索，保留首次进入各代的路径，补全实例到类、类到定义加载器的边。排除 `Reference.referent`，另查弱键身份、软引用和待终结对象。类表与类的内部环不单独算根。原始堆已从设备和本机清理，保留 `*.chains`、`*.jsonl`、`RootProbe.java`、`full.diff`、`Libxposed102Entry.java`、`analyse.rs` 和 `finals.rs`。对象编号仅在各自快照内有效。

- **每代都有的业务强引用**。在 `full.chains` 中，第 2 代路径为 `THREAD Binder@13091820 → threadLocals@140225e8 → table → Entry@23505488.value → RegisterSpec$ForComparison@235ebf58 → Class@235ebf70 → p1@235ec368`。第 3 代同线程另一个槽位指向 `p1@23506a70`，第 4 代由另一条 Binder 线程持有 `p1@233f0ad8`。首代在主线程也有同类引用。各槽的弱键均与本代 `RegisterSpec.theInterningItem` 相同。[ThreadLocalMap.Entry](https://android.googlesource.com/platform/libcore/+/refs/tags/android-13.0.0_r1/ojluni/src/main/java/java/lang/ThreadLocal.java#308)的值是强引用，线程长驻就能留住整代类。
- **与业务无关的首代引用**。上述五组均有另一条强路径。完整组为 `JNI_GLOBAL PathClassLoader@71b4cfd8 → runtimeInternalObjects → Class<android.app.ActivityThread$Griendth>.d → 二维数组 → 元素.c → 对象.b → p1@15802aa8`。最小组的类名后缀变为 `PorFairlm`，目标为首代 `p1@227770d0`。该类由模块外的加载器定义。堆不能确认创建该表的组件或发出 JNI 引用的一方，未改写外部表。最小组的第 2 代能自然释放，第 3、4 代在后续诊断 GC 中消失，早期采样包含回收时序差异。

#### 为什么只清理线程变量还不够

启用 `DownloadPost` 等功能时，安装分享面板入口就会调用 [DexMaker 2.28.6](https://github.com/linkedin/dexmaker/blob/2.28.6/dexmaker/src/main/java/com/android/dx/stock/ProxyBuilder.java#L269-L338) 生成代理。[dalvik-dx 9.0.0_r3](https://android.googlesource.com/platform/dalvik/+/refs/tags/android-9.0.0_r3/dx/src/com/android/dx/rop/code/RegisterSpec.java#40)的 `clearInternTable()` 只清共享表。Debug 在分享面板、好友装饰和协议代理三处用 [withDexMaker](../apps/module/src/main/kotlin/io/github/nuke/oss/app/shared/dex/DexMakerScope.kt) 在调用线程的 `finally` 移除该私有槽位。依赖升级需复查字段和回归测试。

仅做这一步时，第 5 代诊断后旧加载器只剩首代，DEX 仍比空业务组多出 3 × 44,152 KiB。同 PID 继续到第 9 代，诊断后仍有 400,152 KiB，记录到自然 GC 和主动 GC 后各 4 条 `DexFile.finalize` 关闭失败。见 `fixed.chains`、`later.jsonl`、`extra.chains`、`finalizers.log`。异常条数不能逐条对应到模块 DEX。

参考 Android 13 的 AOSP 路径，厂商 ART 的精确提交未知。

1. [ClassLinker 注册](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/runtime/class_linker.cc#5812)及 [JNI 共享库记录](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/runtime/jni/java_vm_ext.cc#81)使用弱全局引用。[DexCache](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/runtime/class_linker.cc#3851)由对应类表持有，[HPROF](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/runtime/hprof/hprof.cc#1097)把这类边放在对象的 `runtimeInternalObjects` 下。
2. [引用处理器](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/runtime/gc/reference_processor.cc#231)先清 Java 弱引用，再从待终结对象标记。[并发复制收集器](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/runtime/gc/collector/concurrent_copying.cc#1681)随后才清 JNI 弱引用并[回收类加载器](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/runtime/class_linker.cc#10222)。因此脚本弱引用变空时，类表和 DEX 仍可能被保留。
3. [native closeDexFile](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/runtime/native/dalvik_system_DexFile.cc#352)遇到仍注册的 DEX 会保留该项并返回失败，[DexFile.finalize](https://android.googlesource.com/platform/libcore/+/refs/tags/android-13.0.0_r1/dalvik/src/main/java/dalvik/system/DexFile.java#350)会抛出真机记录到的断言错误。

Android 13 的 [ThreadPoolExecutor](https://android.googlesource.com/platform/libcore/+/refs/tags/android-13.0.0_r1/ojluni/src/main/java/java/util/concurrent/ThreadPoolExecutor.java#1470)仍声明终结方法。`extra.chains` 的 `FINAL` 列出待终结对象的边，包括脚本线程池子类本身，以及脚本、watchdog、设置、诊断和 FastKV 线程池的模块工厂。它们能使加载器在终结标记阶段再次可达。这里记录的是候选边，未直接采到失败瞬间的 ART 注册表。对照实验支持这一时序解释。改为组合系统线程池，保留执行计时、退出等待和线程追踪，关闭后解除对模块工厂的引用。两项修复一起启用时，诊断组第 3–5 代 DEX 均为 136,940 KiB，`pools-gc.log` 未见关闭失败。

#### 正常业务连续 10 轮

同一 PID 9187 从第 1 代到第 11 代。使用无诊断插桩的 Debug 包 `readyA/B`（原签名，versionCode 6，DEX 均为 46,427,628 字节）。脚本通过当前执行线程的工厂取得改为组合后的脚本执行器，观察加载器、执行器和普通对象的弱引用。全程未请求 GC、堆转储或重启，未削减功能、限制次数或继续裁剪 DEX。

每轮 39 项预期与激活清单完全相同，待适配 0 项，当前 Activity 可用。每轮复用 81 个 Hook，第 1 轮淘汰 0 个，其余每轮淘汰 1 个，替换失败 0 次。新代脚本 UI、定时器、单次设置页恢复和宿主设置入口均通过。旧执行线程、I/O、watchdog、FastKV、MCP 等已追踪线程无交集，未见旧代迟到事件。10 轮都有框架就绪记录，进入第 4、8 代时未取到对应的 HANDOFF 行。见 `series.jsonl`、`summary.json`、`lsposed.json`、`series-gc.log` 和 `final-probe/main.js`。

| 观测点 | 总 PSS (KiB) | DEX (KiB) | LinearAlloc (KiB) | 旧 APK 份数 / PSS (KiB) | 存活旧代 | 线程 | 累计 GC |
|---|---:|---:|---:|---:|---|---:|---:|
| 第 1 代 | 1,289,163 | 46,116 | 50,400 | 0 / 0 | 无 | 381 | 4 |
| 第 3 代 | 1,658,493 | 136,916 | 65,676 | 2 / 3,616 | 1、2 | 423 | 6 |
| 第 11 代 | 1,643,722 | 136,916 | 95,788 | 3 / 5,035 | 1、10 | 411 | 14 |
| 前台静置约 129 秒 | 1,731,585 | 136,916 | 95,844 | 3 / 5,035 | 1、10 | 408 | 14 |
| 同进程回到桌面后 | 1,500,071 | 91,516 | 93,144 | 2 / 2,872 | 1 | 416 | 15 |

第 3–11 代的 9 次逐轮采样，DEX PSS 都是 136,916 KiB。上一轮修复前从第 6 代到第 16 代增加了 453,320 KiB。前台静置期间 GC 计数未变，第 10 代脚本执行器和普通对照对象也都还在。回桌面后再观察，第 15 次 GC 后三者均消失，留下首代和当前代的 DEX。见 `post.jsonl`。GC 计数取 ART 运行时统计，过滤后的日志只包含部分事件。旧 APK 文件映射与旧加载器数量并非一一对应。总 PSS 还包括宿主的 Java 堆、原生堆等，前台静置时两者分别增加 69,333 和 17,988 KiB。

#### 追加 4 轮及残留内存

在上述进程重新进入宿主，再连续重载到第 15 代。4 轮各自复用 81 个 Hook、淘汰 1 个，39 项激活和相同业务断言均通过。各轮 DEX 均为 136,916 KiB，旧加载器为首代及刚退出的一代。再次回桌面后，GC 计数到 20，旧代只剩首代，DEX 再次为 91,516 KiB，旧 APK 映射仍有 2 份共 2,872 KiB。两次后台采样的总 PSS 为 1,500,071 和 1,520,188 KiB。详见 `more.jsonl`、`business.json`、`linear.jsonl` 和 `linear-gc.log`。

两次后台采样的 LinearAlloc PSS 从 93,144 增至 106,756 KiB，净增 13,612 KiB，交换量均为 0。第 12、13、15 代交接采样与各自前一次采样比较，增长均来自地址区间未变的映射。整个追加窗口的虚拟映射总大小也从 278,784 增至 303,872 KiB。AOSP 在[删除加载器](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/runtime/class_linker.cc#2356)时销毁其分配器，[分配器析构](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/libartbase/base/arena_allocator.cc#267)将内存块交回[进程共享池](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/runtime/base/mem_map_arena_pool.cc#104)，[回收空闲页](https://android.googlesource.com/platform/art/+/refs/tags/android-13.0.0_r1/runtime/gc/heap.cc#1539)另有时序。仅凭 `smaps` 无法区分池内空闲页、活跃分配和其他宿主加载器的开销。尚未确定这部分增长的归属或长期上限。

#### 回归、产物和恢复

覆盖真实 DexMaker 生成成功、失败和无关线程变量，脚本执行器与工厂对加载器的引用，以及诊断任务排空和线程退出。修复前复现见 `red.log`、`red-pools.log`，修复后见 `green.log`、`pools-tests.log` 和 `verifyRelease.log`。`verifyRelease` 通过，JVM/Android 单元测试 1,172 项通过，失败、错误和跳过均为 0，含 3 项 Robolectric。未变更的设备工具、脚本 SDK、安装器和拆包检查复用 Gradle 结果。两款应用的 Debug、R8 Release 均通过签名和产物检查，三入口完整，Release 的 `autoHotReload=false`。见 `tests.json`、`apk.json`、`debug.json`、`release.json`。真机只运行 libxposed102，未切换 XP82、模块自身的 Zygisk 入口或改包模式，未操作真实社交功能。

设备独占期间先备份并核对原包和状态。恢复 0.1.2（versionCode 6）后，启动前后及回到原桌面时，APK 和 5 个状态文件的摘要、目录清单、属主、权限与 SELinux 标签均与备份匹配。原有 33 项激活清单一致。临时脚本及授权随状态恢复清除，设备临时目录已移除，未留下 reverse，原有 ADB Shell 的非交互式 root 授权仍可用。见 `diff-initial.json`、`restore.jsonl`、`diff-after.json`、`doctor-after.json` 及 `cleanup.log`。

### 2026-12-20 LinearAlloc 持续增长与首代加载器滞留深挖

本轮从 `dev` 的 `2ffeffa` 开始。独立备份、脱敏实验数据、只读 ART 检查器及日志均保存在本机忽略目录 `artifacts/reload-memory-deep/`。原始堆转储、临时 worktree 和临时诊断 APK 已在分析完成后清理。

#### ART LinearAlloc 持续增长的根因与修复

结合真机（PJA110，Android 13，ART APEX `339990000`）拉取的 `libart.so`（SHA-256 `8ee6de4a42e576226deb97ae69f610b2fcd3f3f0ae58926e6b3fa860087212da`）、`libartbase.so`（SHA-256 `5f49aa8aa62f45f1cbe04f4f6dacddb496cfa089516cc7975be18ec4dfd11338`）及自研只读检查器 `art_linear_inspect.c` 直接对账 `/proc/<pid>/mem` 与 `/proc/<pid>/smaps`（虚拟大小偏差 0 KiB，常驻页偏差 0–72 KiB）：

- **正常回收路径（排除项）**：`Runtime::arena_pool_`（`+0x210`，`low_4gb=false`）承载全部 `dalvik-LinearAlloc` 映射。`ClassLinker::DeleteClassLoader`（`0x2a059c`）在类加载器卸载时销毁其 `ArenaAllocator` 并通过 `MemMapArenaPool::FreeArenaChain` 归还链表；后台 `Heap::Trim()` 调用 `TrimMaps()` 对空闲链表逐块执行 `madvise(MADV_DONTNEED)`。20 轮实测中每次 `trim` 后 `freeArenas` 常驻页均归零且可被后续代际复用（如 `384 → 0`、`558 → 11`）。非 boot `ClassLoader` 汇总在干净 `trim` 点保持有界（`28.5–29.9 MiB`），`unaccounted`（含 `DexCachePair<Class>`）稳定在 `13.1–14.1 MiB`。
- **已证实的主泄漏根因（宿主 `libjato.so`）**：抖音的 `libjato.so`（`com.bytedance.common.jato.boost.DexCacheExpandOpt.expandInner`）在启动后约 20–50 秒通过 `ShadowHook` 挂钩 `art::ClassLinker::RegisterDexFileLocked`（`0x99df0..0x9a050`）。其初始全量扫描（`0x994b8..0x994c4`）与注册钩子（`0x99e80..0x99e8c`）在调用 `ClassLinker::GetOrCreateAllocatorForClassLoader(class_linker, loader)` 时均硬编码 `mov x1, xzr`（`loader = nullptr`），将每个新注册 DEX 的扩容 `resolvedMethods`（`4096 × 16 = 64 KiB`）和 `resolvedFields`（`4096 × 16 = 64 KiB`）强制分配进进程级永不销毁的 `Runtime::linear_alloc_`（`bootLinearAlloc`），并立即 `memset` 清零触发缺页（每加载 1 个 DEX 永久常驻 `+128 KiB`）。扫描抖音 `base.apk` 全部 55 个 DEX 确认，`expandInner` 仅出现在 `classes53.dex`，且无 `DexCacheExpandOpt.expand(...)` 以外的直接调用者。
- **已证实的放大器（Android 13 ART）**：`libart.so` `LinearAlloc::AllocAlign16`（`0x52241c`）与 `libartbase.so` `ArenaAllocator::AllocWithMemoryToolAlign16`（`0x1ba3c`）计算对齐填充的指令序列为 `sub w9, w8, #1; and x9, x9, #0xf; sub x9, x9, x8`，即 `((ptr_ - 1) & 0xf) - ptr_`，在无符号比较下恒下溢并跳转 `AllocFromNewArena`。叠加 `AllocFromNewArena(65536)`（`libartbase.so` `0x1baac`），每次 `64 KiB` 分配都会新开一个 `128 KiB` 虚拟 arena 并插到 `arena[0]` 之后，造成 50% 永久闲置虚拟空洞（`full` 每轮虚拟增长 `+5,888 KiB`）。
- **单变量对照与 20 轮前后对比**：

| 实验（数据文件） | 已加载 DEX / 轮 | `bootLinearAlloc` 每轮增量 | `bootLinearAlloc` 起止 (KiB) | `smaps` LinearAlloc PSS (KiB) | `smaps` 虚拟上限 (KiB) | 说明 |
|---|---:|---:|---:|---:|---:|---|
| `exp1-java`（6 轮） | 1 | +128 KiB | 3,172 → 16,960 | 29,108 → 51,528 | 139,264 | 无 Kotlin/Hook/业务；首轮后台前一次性跳升 `+12,364 KiB` |
| `exp2-empty`（6 轮） | 7 | +896 KiB | 3,152 → 21,936 | 28,752 → 57,420 | 153,856 | Kotlin 入口跳过业务；首轮重载跳升 `+13,836 KiB` |
| `exp3-noreload`（0 轮，3 分钟） | 0 | 0 | 3,164 → 17,820 | 31,928 → 48,180 | 197,120 | 0 重载；25s 内一次性跳升 `+14,236 KiB` 后趋平 |
| `exp4-full20`（20 轮，修复前） | 23 | +2,944 KiB | 3,184 → 76,556（+73,372） | 35,856 → 76,776 → 88,404 → 103,244 → 116,552 | 352,512（持续爬升） | `g1_trim` / `g6_trim` / `g11_trim` / `g16_trim` / `g21_trim` |
| `exp5-fix20`（20 轮，修复后） | 23 | 0 KiB（0 新 arena） | 3,180 → 3,200（+20） | 34,392 → 43,732 → 44,044 → 44,336 → 47,776 | 239,616（`g11_trim` 起锁平） | `g21_trim` 有 2 个未 GC 代际（`oldApk=3`）；`freeArenas` 常驻始终为 0 |
| `exp5b-script`（5 轮，带受控脚本） | 23 | 0 KiB（0 新 arena） | 3,184 → 3,240 | 26,856 → 46,356（`g6_trim`） | 194,176 | 35/35 激活、`lateOldEvents=0`、`workerOverlapCount=0` |

- **项目内修复**：新增 [HotReloadDexCacheGuard.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/HotReloadDexCacheGuard.kt) 并在 [TikTokHostAdapter.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/TikTokHostAdapter.kt) 仅于 Debug（`BuildConfig.DEBUG`）且 `libxposed102` 主进程直接注册（同时加入 `FailureRecorder` 保护集，不走 `@HookEntry`，不出现在设置 UI，Release / XP82 / Zygisk / 子进程均不启用）。安全模式下仅注册为 `DISABLED`，不加入 `expectedFeatures()` 也不安装 Hook；正常模式下若目标类或方法不可用（`Unavailable`）或安装失败（`InstallFailed`），均明确抛出异常并由 `FeatureManager` 标记为 `FAILED`，避免假阳性 `ACTIVE`。它以 `Class.forName(..., false, hostClassLoader)` 解析 `DexCacheExpandOpt`，不触发 `<clinit>`，不调用原生 `expandInner`/`disableExpandInner`，仅对两个静态 boolean `expand` 重载返回 `false`（复用宿主自身 AOSP/安全模式跳过路径）。剩余约 `+55 KiB/轮` 漂移位于宿主自身 `PathClassLoader`（`0x77672d9c90`，`g6_trim → g21_trim`: `24,984 → 25,676 KiB`），已证明与模块 `bootLinearAlloc` 泄漏无关。

#### 首代 ClassLoader 无法回收的根因与责任归属

沿上一轮引用链在 `javaA/B` 零业务探针（`TableProbe.java` + Rust 解析器 `inspect_table.rs`）上完成第 1→2→3 代运行时快照比对（见 `java-gen1-nonnull.table`、`java-table-checkpoints.log`、`java-gen3-nonnull.table`）：

- **真实引用链**：`JNI_GLOBAL → PathClassLoader（系统加载器） → android.app.ActivityThread$<随机类名> → static volatile [][] d → 槽位 51（a = 0x34_00000033） → p1（io.github.nuke.oss 首代加载器）`。
- **创建方与机制**：动态类由 LSPosed v2.2.3（7982，`lsposed_arm64.so` / `framework.dex`）创建，用作 Java 侧 GlobalRef 替代表（含 `block()`、`read(long)`、`write(long, Object)`、`reset()`，16 桶、第 0 桶 256 槽）。冷启动 `ActivityThread.attach → b.intercept() → z0.loadModule(x1Var, 0L, null)` 期间，LSPosed 按顺序写入槽位 0–49（框架类加载器、JDK/LSPlant 类及 7 个引导 Hook 三元组）、槽位 50（设备上另一 XP82 模块）、槽位 51（本模块首代 `p1`）与槽位 52（`Class<java.lang.Thread>`）。热重载代际（`z0.loadModule(x1Var, j2 != 0, bundle)`）从不写入该表：第 1、2、3 代各检查点及 Gen 3 堆转储中 `d` 均冻结在完全相同的 53 个非空节点。
- **责任与处置**：100% 归属 LSPosed v2.2.3（非 ART、非模块业务或 Hook 框架实现问题）。代价严格为 O(1) 常数（20 轮后仍仅 1 个首代加载器、`~744–808 KiB` `LinearAlloc`、1 份 DEX 映射）。从模块内篡改 LSPosed 随机混淆的内部句柄表既违背边界也存在破坏原生句柄读写的风险，故不作项目内 hack。

#### 验证与恢复

- **真机验收**：`exp5-fix20` 连续 20 轮无主动 GC、无 HPROF，`dev-reload.json` 全部 `34/34`、`pending=0`、`reused=73`、`retired=0`、`replacementFailures=0`；LSPosed 日志确认每代均输出 `dex_cache_expand_guard_installed methods=2`。`exp5b-script`（`Workflow Probe` 通过真实授权弹窗启用）连续 5 轮全部 `35/35`、`ticks=9..10`、`uiOk=true`、`settingsResumes=1`、`lateOldEvents=0`、`workerOverlapCount=0`；第 6 代弱引用自然回收仅剩 `[1, 5]` 加载器、`[5]` 执行器与哨兵，第 2–4 代均已自然回收。真实设置页未出现 `HotReloadDexCacheGuard`。
- **构建与自动化测试**：新增 `HotReloadDexCacheGuardTest`，扩展 `TikTokHostAdapterTest` 覆盖 Debug/Release、安全模式跳过、目标缺失标记 `FAILED` 与多入口边界，并更新 `HookEntriesTest` 排除直接注册的守护类。`verifyRelease` 通过（日志 `verifyRelease.log`、`verifyRelease-review-fix.log`），JUnit 合计 1,180 项通过、0 失败/错误/跳过，`tools/check_boundaries.py` 通过，Debug 与 R8 Release APK 产物检查均通过（Release `autoHotReload=false`）。
- **清理与恢复**：已清理设备临时文件（`/data/local/tmp/nuke-*`、`/sdcard/NukeDev-*`、临时脚本及状态文件）与本地临时 `wt-diag` / 诊断 APK。重装原 `0.1.2`（versionCode 6）并恢复 6 个状态文件，启动前后 `snapshot diff` 均为 `matches=true`、`apkMatches=true`、`missing=[]`、`extra=[]`、`changed=[]`；LSPosed 日志确认原 33 项功能全部 `ACTIVE`；`nuke-dev --json doctor` 确认 `reverse=[]` 且 ADB root 授权完好。

### 性能参考目标

以下为经验参考基线而非硬性门禁（例如真机单次 `adb install -r` 本身即需数秒）。使用相同设备、构建缓存条件和业务场景复测，报告样本量、中位数和范围，并记录首次构建、增量构建和无改动构建的差异。

| 指标 | 目标 |
|---|---|
| 普通 Kotlin 增量构建 | 10 秒以内 |
| 从开始安装 APK 到业务恢复 | 5 秒以内 |
| 从常规修改完成到取得有效验证反馈 | 30 秒以内 |
| 工作量可比的单批复杂功能开发 | 20–25 分钟 |

本轮构建对照使用同一台 Mac、独立工作树及共享的 Gradle 构建缓存，交替修改 `ModulePackage.kt` 的同一处 Kotlin 字符串。首次构建每侧采样一次，温热缓存增量每侧采样三次。

| 实测指标 | 基线 | 最终实现 |
|---|---:|---:|
| 首次隔离构建 | 59.07 s | 46.78 s |
| 无变化（温热缓存） | 0.57 s | 0.52 s |
| Kotlin 增量构建中位数（范围） | 4.13 s（4.05–12.50） | 4.66 s（3.91–9.92） |
| `adb install -r` 中位数 | 1.88 s（1 次） | 1.93 s（10 次） |
| 安装命令发起到运行时就绪且脚本 UI 恢复 | 缺少同等业务证据 | 4.68 s（4.55–5.77） |
| 安装命令发起到设置入口与脚本场景断言完成 | 缺少同等业务证据 | 9.47 s（8.62–10.31） |

基线资源身份检查存在已知错配，无法用其注册日志作为完整业务恢复的耗时。最终框架交接阶段的 9 个有效样本中位数为 406 毫秒（337–859 毫秒）。增量构建和场景验证分段采样的中位数合计约 14 秒，尚无同一轮从常规修改到场景断言结束的连续计时。单批复杂开发时间也缺少可比样本。
