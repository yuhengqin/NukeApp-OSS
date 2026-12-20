# NukeApp-OSS 开发调试与热重载修复方案

**核心实现已落地，审查基线为 `dev` 的 `633b895`。** 真机验收记录见文末。仍需确认长时内存回收及自动连播自然片尾的行为，Release 保持关闭热重载。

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
- [ ] 无重复 Hook、重复动作或未释放的旧任务。检查连续重载后的内存、线程存活状态和异常记录。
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
