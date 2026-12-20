# NukeApp-OSS 开发调试与热重载修复方案

**状态为待实施，审查基线为 `dev` 的 `633b895`。** 本方案保留 Gradle 增量构建、Robolectric、[nuke-dev](../tools/dev_device/README.md) 和 libxposed102 热重载。先保证真机数据可恢复、业务验证结果可信，再缩短修改代码到取得反馈的时间。

| 阶段 | 优先级 | 任务 | 完成条件 |
|---|---|---|---|
| 一、基础设施 | P0 | A01–A05 | 测试包身份一致，错误操作能被拦截，恢复失败可回滚 |
| 二、热重载 | P0 | B01–B03 | 正常业务运行时，能在同一进程验证新行为，失败时能明确诊断 |
| 三、真机自动化 | P1 | C01–C03 | 常用场景可重复执行，断言和耗时可复核 |
| 四、日常验证 | P1 | D01 | 历史问题可在本地回放，按变更范围选择验证方式 |

先完成前两阶段，再根据实测耗时安排后两阶段。暂不引入自研 Kotlin DEX 加载器、专用 MCP Server 或 Appium。

## 审查基线

在 PJA110、Android 13、抖音 40.7.0、LSPosed 2.2.3 的历史日志中，同一进程从第 1 代切换到第 2 代耗时 920 毫秒，复用了 2 个 Hook。两代都只启用了 `Init`，待适配查询分别为 227 和 5 个。[宿主注册逻辑](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/TikTokHostAdapter.kt)在有待适配查询时会提前返回。另一次正常启动记录中的 33 个激活项属于不同进程。

这次记录证明了初始化阶段能交接。完整业务恢复、当前页面继续工作以及从编译到取得验证结果的总耗时仍需实测。后续应以每轮实际配置和预期功能清单为准。

## 第一阶段　修复基础设施

### A01　统一构建身份

在[模块构建配置](../apps/module/build.gradle.kts)中统一生成安装包的 `versionName` 和资源校验使用的 `BUILD_ID`，保留 `-Pnuke.versionCode`、`-Pnuke.versionName` 覆盖方式。保留 [ModulePackage](../apps/module/src/main/kotlin/io/github/nuke/oss/app/shared/activity/ModulePackage.kt) 对资源版本的检查。基线测试构建曾出现 `versionName=0.1.2-hr2`、`BUILD_ID=1.0`，会导致资源访问被拒绝。

将 Dex 适配缓存标识与展示版本分开，主进程和子进程使用一致的宿主版本标识、查询定义和缓存格式版本。普通业务改动应复用有效结果，查询或格式变化必须使受影响结果失效。验证默认构建和版本覆盖构建的清单、资源加载、设置入口、缓存命中及失效行为。

### A02　保证快照和设备恢复可回滚

改造[快照工具](../tools/dev_device/nuke_dev/snapshot.py)。目前恢复流程会先删除原文件再解压，且可能忽略命令失败。优先在隔离副本中验证以下步骤。

1. 记录目标设备、包名、版本、签名、原 APK、配置及缓存清单。检查备份可读、完整，确认原 APK 可以装回。
2. 恢复前校验备份所属设备、目标目录和文件范围，防止跨设备或错误路径恢复。确保恢复期间没有并发写入。
3. 解压到同一文件系统的独立暂存目录，逐项验证哈希、文件归属、权限和 SELinux 上下文。
4. 保留原目录，切换后再次核对。失败时回滚，回滚失败时保留可恢复副本并明确报告。
5. 原安装、配置及生效状态核对通过后，只清理本轮创建的文件、授权和端口映射。

覆盖空快照、损坏归档、空间不足、解压失败、USB 断连和进程中断。未完成恢复时保留本地记录，重连后先核对设备和实际状态，再继续恢复。

### A03　保护真机操作

统一[CLI](../tools/dev_device/nuke_dev/cli.py) 和[设备工具](../tools/dev_device/nuke_dev/device.py)的操作检查。按文本或 ID 定位后，核对前台应用、实际目标控件的文字、描述和操作类型。目标不唯一、无法判断或前台切换时停止操作。坐标操作及 Maestro 流程同样要限定场景，避免误触点赞、关注、发送、删除或移除。

用模拟控件覆盖敏感标签、仅传 ID、选择器缺失、页面变化和错误应用。真机只验证允许的操作。清理命令只接受本轮登记的路径和端口，删除失败不得报告已清理。

### A04　修复 APK 安装预检

复用[正式 APK 检查](../tools/check_apks.py)中适用于单个模块包的校验，覆盖包名、签名、版本码、入口元数据、作用域和 DEX。兼容 R8 重命名，避免依赖 `GeneratedHookEntriesKt` 的明文类名。安装前确认可恢复性，安装后读取实际版本和签名。

用真实 Debug、R8 Release 包验证预检一致性。对错误包名、签名不匹配、入口缺失和无法恢复原版本的输入，在安装前明确拒绝。

### A05　补齐 Gradle 缓存输入

逐项对照[根构建脚本](../build.gradle.kts)和检查工具的实际读取范围。例如 [check_boundaries.py](../tools/check_boundaries.py) 会读取两个应用的 `build.gradle.kts`，对应任务必须声明这些输入。覆盖脚本、配置、资源、依赖锁和影响结果的构建参数。

在隔离工作树验证无变化时能复用缓存，逐类修改输入后相关检查会重新执行，恢复后结果一致。保留同一工作树内的 Gradle 串行锁及构建内部的并行执行。

## 第二阶段　完善 libxposed102 热重载

### B01　管理运行时交接与资源释放

以 [Libxposed102Entry](../core/loader/src/main/kotlin/io/github/nuke/oss/loader/libxposed102/Libxposed102Entry.kt)、[RuntimeAssembly](../apps/module/src/main/kotlin/io/github/nuke/oss/assembly/RuntimeAssembly.kt) 和 [DefaultHookService](../core/runtime/src/main/kotlin/io/github/nuke/oss/hook/runtime/DefaultHookService.kt) 为主要检查点。

1. 交接前检查所有权、适配状态及运行中的任务。扫描、下载写入等任务无法安全交接时，延迟或拒绝重载，保持旧运行时可用。
2. 关闭旧代时核对后台线程、定时器、监听器、QuickJS 会话、JNI 引用及原生服务。关闭失败不得继续声明旧代已准备就绪。
3. 保持进行中调用的订阅快照和前后回调配对。新代只接管匹配的句柄，清理未接管项，防止重复注册和旧 ClassLoader 残留。
4. 交接后若无法初始化或恢复，报告具体失败阶段及是否需要冷启动。旧代已经关闭时不得假设还能回滚到该实例。

参考 [libxposed API 102 生命周期约定](https://libxposed.github.io/api/io/github/libxposed/api/XposedModuleInterface.html)。单个 Hook 的原子替换不能保证所有业务同时恢复。

**构建范围建议**　Debug 开启自动热重载，Release 在完整验收前暂时关闭。同步核对入口回调、两种构建的元数据、R8 检查和修补器兼容性。XP82 和 Zygisk 保持现状，LSPatch 单独验证。正式包是否开启留待真机验收后决定。

### B02　恢复当前宿主状态

框架不会自动重放所有启动事件。[ResumedActivity](../apps/module/src/main/kotlin/io/github/nuke/oss/app/shared/activity/ResumedActivity.kt) 依赖后续生命周期回调，[自动连播](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/KeepAutoPlayOn.kt) 初始前台状态为关闭。重载后需要重新获取当前有效状态，并验证已有页面在不切后台、不换作品时能否继续工作。

| 功能 | 需要恢复或确认的内容 |
|---|---|
| 自动连播 | 当前作品、播放状态、前后台、评论面板和过期事件，避免重复翻页 |
| 透明度 | 当前控件、宿主原值、净屏组合和解绑恢复 |
| 评论区 | 已打开的列表、输入框、主题和复用后的样式 |
| 右栏按钮 | 已创建控件、显示状态和事件绑定，避免重复插入 |
| 下载 | 写入及取消状态，无法安全交接时保留当前任务并拒绝重载 |
| 脚本 | 已启用脚本、授权状态、旧订阅释放及新会话实际运行结果 |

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

## 第三阶段　完善真机自动化

### C01　统一设备锁、会话与日志

沿用 Python、ADB、UIAutomator2 和 Maestro。以下为拟议的 CLI 用法，具体可用命令以 [nuke-dev 说明](../tools/dev_device/README.md) 为准。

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

- 同台设备的写操作和一致性快照共用独占锁，避免会话内嵌套加锁。构建和本地测试可在独立工作树推进。
- 标准 logcat 与 LSPosed 模块日志分开读取。仅在已有授权时读取受限日志，按本轮时间、进程与代次过滤，处理日志轮转。更新现有 `runtime_ready` 示例。
- 通过条件等待和超时控制取代反复查询。区分操作失败、断连、超时、缺样本和断言失败。每轮只输出脱敏摘要及证据路径。

### C02　复用业务测试场景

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

保留 [gfxinfo 解析和 Perfetto 采集](../tools/dev_device/nuke_dev/frames.py)。按表头解析帧时长，固定 16.67 毫秒只作为独立参考指标。优先使用 [FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline) 的实际帧时限判断卡顿，区分 60、90、120 Hz 和动态刷新率。采集失败或没有有效帧时报告无效，不能按零卡顿处理。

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

- [ ] 正常业务已激活且适配完成后，连续热重载 10 次。记录每次进程 PID、代次、预期功能、实际状态和可观察的新行为。
- [ ] 保持宿主进程和当前页面，验证连播、透明度、评论区及下载。再覆盖前后台切换、页面复用和重新进入。
- [ ] 无重复 Hook、重复动作或未释放的旧任务。检查连续重载后的内存、线程和异常记录。
- [ ] 验证初始化失败、配置不兼容、重载被拒绝和冷启动恢复，确认工具不会误报成功。
- [ ] 原 APK 与配置逐项核对 SHA-256，确认原功能恢复。无真实社交操作、无无关数据修改，本轮临时产物和授权均已清理。
- [ ] 最终 `verifyRelease` 通过，分别报告 JVM、Robolectric、构建、APK 检查、安装和真机结果。未覆盖的入口、设备或样本明确列出。

### 性能目标

以下为初步目标。使用相同设备、构建缓存条件和业务场景复测，报告样本量、中位数和范围。记录首次构建、增量构建和无改动构建的差异。

| 指标 | 目标 |
|---|---|
| 普通 Kotlin 增量构建 | 10 秒以内 |
| 从开始安装 APK 到业务恢复 | 5 秒以内 |
| 从常规修改完成到取得有效验证反馈 | 30 秒以内 |
| 工作量可比的单批复杂功能开发 | 20–25 分钟 |
