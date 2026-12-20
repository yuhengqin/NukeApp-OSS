<p align="center"><img src=".github/icon.svg" width="128" alt="NukeApp-OSS"></p>

<p align="center">
  <a href="https://github.com/yuhengqin/NukeApp-OSS/stargazers"><img alt="Stars" src="https://img.shields.io/github/stars/yuhengqin/NukeApp-OSS?style=flat-square&logo=github" /></a>
  <a href="https://github.com/yuhengqin/NukeApp-OSS/actions/workflows/ci.yml"><img alt="CI" src="https://img.shields.io/github/actions/workflow/status/yuhengqin/NukeApp-OSS/ci.yml?branch=dev&style=flat-square&label=CI" /></a>
  <a href="https://developer.android.com/"><img alt="Android" src="https://img.shields.io/badge/Android-arm64--v8a-3DDC84?style=flat-square&logo=android&logoColor=white" /></a>
</p>

# NukeApp-OSS

NukeApp-OSS 是给**抖音**（`com.ss.android.ugc.aweme`）用的 Android Hook 模块。适配完成后，点按视频右侧分享按钮下方的「Nuke」即可打开模块设置。也可以从**抖音设置 → NukeApp-OSS** 进入。开关显示已保存的选择，功能行和模块调试页会提示更改何时生效。

## 能做什么

设置页按分类列出功能。默认开启「视频右侧入口」和「禁用双击点赞」。首次使用时还可以选择模板，批量开启其他功能。

| 分区 | 分类 |
| --- | --- |
| 视频 | 推荐流、播放控制、画质与缓存、视频页面、手势与操作、弹幕、广告 |
| 社交 | 评论、消息、聊天玩法、分享与转发、个人主页、隐私 |
| 应用 | 插件入口、布局与显示、使用时长、应用与系统、其他 |

举几个例子：不上报已读状态（可只对黑名单或白名单里的会话生效）、自定义火花天数（只有你自己看得到）、自动续火、自动领取火星（每天定时领取一次，可只选部分好友）、自动抢红包、聊天消息复读（气泡旁边的「+1」）、去除转发数量限制。每一项在设置页里都有一句说明。

在「分享与转发」开启「快捷复制直链」后，分享面板会按当前作品可用的资源显示「复制视频直链」和「复制音乐直链」。两项分别使用作品详情中的播放源和配乐源，无需开启「查看视频详细字段」，不影响普通分享链接。直链可能包含临时访问参数，请谨慎分享。

在抖音内的模块设置页打开「保存目录」，可分别为视频、图片、音频和表情选择文件夹。请在系统选择器里允许抖音长期读写该文件夹。修改只影响之后发起的模块保存任务。恢复默认不会移动文件或撤销抖音已有的权限。导出配置只包含各类是否使用自选位置，换设备后请重新选取。目录移动或授权失效时，保存会停止并提示重选。

在「分享与转发」开启「作品下载」后，打开分享面板，点「作品下载」，按作品提供的资源选择「下载视频」「下载当前图片」或「下载音乐」。图集只保存当前页。无法判断页码时，请先重新选图。作品或资源有变化时，请重新打开分享面板。已开始的任务会继续保存选定的内容。默认位置分别是 `Movies/douyin`、`Pictures/douyin` 和 `Music/douyin`。抖音原生下载仍使用自己的位置。

在「评论」中可以分别开启「从详情页保存表情」和「长按下载收藏表情」。点开评论中的表情，在详情页点「保存表情」。收藏的表情请在评论输入区打开「自定义表情」，长按一张表情，再长按菜单里的「长按下载」。短按该按钮只显示操作提示。动图优先，视频表情转为 GIF，保存成静图时会提示。所有表情默认保存在 `Pictures/douyin/comment`。

开启相应功能后，也可以长按他人头像大图，或从语音、表情评论的长按菜单保存。头像默认放在 `Pictures/douyin/avatar`，评论语音在 `Music/douyin/audio`。

保存超过 300 毫秒会显示进度，可单独取消。总大小未知时只显示已接收的大小，写入并发布后才提示成功。退出页面后任务继续，原页面不再显示提示。图片、音频、头像和表情每项最多 128 MiB。普通视频不受此限制，请为临时文件和成品预留足够空间。

「自动连播」保留抖音方案和模块方案。开启「显示连播按钮」后，可选择可拖动的悬浮按钮或跟随右栏透明度的内嵌按钮。默认每次启动开启连播。勾选「记住上次开关状态」后，显示按钮时会恢复上次手动选择。模块方案在确认当前视频播完后翻一页，暂停、读评论或切到后台时不翻页，返回后不会补翻。同时开启「播放结束自动暂停」时优先暂停。直播间和图集按各自的停留时间翻页，设为 0 即停留在当前页。

「自定义控件透明度」把顶部设置作为不透明度上限，抖音仍可主动淡出顶栏。作品文案默认跟随底部控件，可单独调到 0%–100%。无法单独识别正文时仍跟随底部。右侧设为 0% 时，按钮完全透明，仍占位且可点击。悬浮连播开关独立显示。设回 100% 后由抖音控制显示。

「隐藏视频主界面控件（组件）」保留自定义组件名，可隐藏点赞、评论、收藏、分享和音乐封面。隐藏后图标和计数都不能点击。「听抖音」仍保留。头像与关注标志无法可靠分离，抖音自带的「不喜欢」尚未确认，暂不提供这两项预设。

「评论区外观」沿用抖音「设置 → 背景设置 → 对评论区生效」。模块只覆盖已选的文字颜色和列表背景。关闭透明背景、清空字色并停用背景图后，可识别的评论页会恢复原生样式。若未刷新，请重新打开评论区。分享面板中选取或移除的图片在下次打开评论时生效，有图片时优先显示图片。透明时底层可能是深色，请注意文字对比度。目前仅适配能识别的 View 评论列表和输入框。

「隐藏顶部菜单项」和「隐藏底部菜单项」分别作用于对应栏。无法识别来源的列表保持原样，全部勾选时至少保留一项。

在抖音内打开模块调试页，选择「重新适配（保留配置）」可以重查全部目标。取消或中断会保留上轮结果。部分成功时可查看未匹配的查询，子进程同步失败时请重试。适配恢复的功能可逐项确认解锁，故障摘要保留在详情中。重启抖音后按原开关生效。另一个入口「清理配置文件」会删除设置。

「应用与系统」里的「提示框关键词」支持每行一词，保存时去重并忽略空行。当前没有已验证可安全关闭的提示，列表只保存，分享、评论、操作确认等窗口不受关键词影响。已有的专项拦截仍按各自开关运行。

除了内置功能，还能在设置页的「脚本」页导入 `.nks` 脚本包，用 JavaScript 写自己的功能。脚本怎么写、怎么打包见[脚本 SDK](sdk/script-sdk/README.md)。

## 需要什么

- Android 8.1（API 27）及以上。
- 抖音（不含国际版 TikTok）。
- 下面三种方式里选一种让模块进入抖音。三种方式的功能一样，区别只是怎么把模块放进去：

| 方式 | 适合谁 | 要求 |
| --- | --- | --- |
| Xposed | 已经在用 LSPosed 之类的框架 | 支持经典 Xposed（API 82）或现代 libxposed（API 102）的框架 |
| Zygisk | 有 root，用 Magisk、KernelSU 等 | 开启 Zygisk，设备是 `arm64-v8a` |
| 修补 | 没有 root | 用 NukePatcher 给抖音打补丁，Android 9 及以上，4 KiB 页大小 |

同时启用了多种方式也没关系：同一个进程里只有最先到达的那个入口生效，不会重复 Hook。

## 安装

### 第一步：拿到模块 APK

用 Xposed 或 Zygisk 方式时，要把 NukeApp-OSS 的 APK 装到手机上，设置页本身就在这个 APK 里。用修补方式时不用安装它，只要把这个 APK 作为文件选进 NukePatcher。

### 方式一：Xposed

1. 在框架里启用 NukeApp-OSS，作用域选抖音。
2. 彻底重启抖音（强行停止后再打开）。

### 方式二：Zygisk

1. 把模块 APK 改名为 `.zip`（也可以在模块首页「导出模块 APK」，再改名）。**这个 zip 必须和已安装的 APK 是同一个构建。**
2. 在 root 管理器里「从本地安装」这个 zip。
3. 确认 Zygisk 已开启，并且抖音**不在**排除列表（DenyList）里，否则模块可能不会被加载进抖音。
4. 重启手机。

### 方式三：修补（没有 root）

1. 安装 NukePatcher，打开「修补」页。
2. 分别选一个 NukeApp-OSS 模块 APK 和一个完整的单 APK 抖音安装包。
3. 校验通过后开始修补，签名并核对嵌入内容后导出。
4. 自己安装导出的 APK。

## 使用

首次启用 Nuke 或版本变动后出现「正在适配 NUKE 功能」时，模块正在检查当前抖音版本的功能兼容性。完成后抖音会自动重启，可用功能将按设置生效。如果适配失败，可以重试或先使用抖音，下次启动时会继续适配。

首次适配并重启后，视频右侧的「Nuke」按钮会高亮一次。点按按钮就能进入设置，也可点「知道了」继续看视频。更新或手动重新适配不会重复引导。

在模块的**应用 → 插件入口**中选择一个快捷入口，默认使用视频右侧入口。切换后，打开对应页面即可使用新入口。新入口出现前，原入口会继续保留。

| 快捷入口 | 怎么打开 |
| --- | --- |
| 视频右侧入口 | 点按分享按钮下方的「Nuke」 |
| 首页侧边栏入口 | 打开首页左上角的侧边栏，点按「Nuke 设置」 |
| 长按底栏「我」 | 长按「我」，单击仍进入个人主页 |

升级或导入旧配置时，原先只开启一项就保留该项。开启多项时，按上表顺序保留第一项。全部关闭时，恢复默认的视频右侧入口。

**抖音设置 → NukeApp-OSS** 是固定入口，切换快捷入口或进入安全模式后仍保留。精简界面时，请给自己留一条能进入抖音设置的路径。快捷入口依赖对应控件，隐藏底栏「我」后就无法长按它。若重启后仍隐藏该标签，会尝试保留视频右侧入口。

按分类或搜索找到功能，点功能行可以预设参数。功能关闭且未运行时，保存参数不会提示重启。已运行的功能如仍使用旧参数，设置页会标明，选项弹窗会列出待更新的参数。退出时只提示本次新增或改动的待重启功能，改回运行值后不再提示。

禁用双击点赞、双击打开评论、播放结束自动暂停等开关在下次对应操作时生效。跳过开屏广告、隐藏青少年模式弹窗要等抖音下次尝试展示时才能看到效果。隐藏头像关注按钮、移除消息页顶部好友、屏蔽相关推荐、强制转发、隐藏评论区相关搜索和自动勾选原图会在下次加载内容、重建菜单或打开页面时生效。关闭这些功能也不会改动已经显示的内容或撤回已执行的操作。

净屏、控件透明度和系统栏会在能识别当前播放页或窗口时更新。聊天行、作者页和菜单上的改动可能需要重新进入页面或打开面板。长按倍速从下一次按下开始使用新方向。章节跳过和评论暂停会等到能确认当前作品和播放器时再执行。

自动连播的模块方案从新的播放场景开始计时，按钮可单独切换。切换连播方案、启停宿主方案要重启抖音。隐藏视频组件时，评论和分享按钮可单独更新。点赞、收藏、音乐封面和自定义组件列表需要重启，设置页会列出仍在等待的参数。

播放倍速在下次准备播放时生效，清晰度在重新取得码率列表后生效。视频和评论过滤从下一批内容开始，已隐藏的作品或评论需要重新加载。精简菜单后要重新打开面板，彩色弹幕只影响新生成的样式。已读范围只影响接下来的已读判断，不能撤回已发出的回执。

如果新参数缺少适配或应用失败，功能行会说明原设置是否仍在使用。可改回原参数，缺少适配时也可到模块调试页重新适配。

显示「重启后生效」的功能和参数仍需重启抖音。涉及小程序的功能还要等相关进程重新启动。禁用代码补丁需要在系统设置中强行停止抖音再打开，模块加载前已经执行的补丁可能仍无法阻止。遇到适配缺失或故障锁定，请先到模块调试页查看原因。

## 出问题时

**抖音里没有「NukeApp-OSS」这一行**

- Xposed：检查作用域里勾了抖音，并且彻底重启过抖音。
- Zygisk：依次检查 Zygisk 是否开启、模块是否启用、抖音是不是在 DenyList 里、有没有重启手机、设备是不是 `arm64-v8a`。然后在电脑上看日志（需要 adb）：

  ```bash
  adb logcat -c
  adb shell am force-stop com.ss.android.ugc.aweme
  adb shell monkey -p com.ss.android.ugc.aweme -c android.intent.category.LAUNCHER 1
  adb logcat -d -s 'NukeApp-OSS/Zygisk'
  ```

  看到 `zygisk_started` 说明运行时起来了。抖音进程里有时看不到这条日志，这时可以读抖音数据目录里的 `cache/nukeapp-zygisk.txt`（需要 root）：里面记着这次启动有没有走到模块、`bootstrap` 是 `returned` 还是 `failed`，失败时还写着停在哪一步。
- 修补：确认装的是修补后的那个包，而不是原版。

**某个功能没效果**：先查看功能行的运行提示。Release 包安装后也需要重启抖音。抖音更新后，部分功能依赖的内部代码可能变了，这样的功能会失效，需要等模块跟进。

开发用 Debug 包可在支持 API 102 热重载的框架中尝试同进程更新。Android 会逐步回收旧代码，首次加载的代码可能保留到抖音进程退出。连续更新时内存占用仍可能上升。

## 组成

两个应用互相独立：

| 名称 | 应用 ID | 作用 |
| --- | --- | --- |
| NukeApp-OSS（模块） | `io.github.nuke.oss` | 三种入口都带上的模块，加设置管理界面（中英文）。可以把模块 APK 按原字节导出。 |
| NukePatcher | `io.github.nuke.oss.patcher` | 把模块嵌进抖音的修补器，用固定版本的 [LSPatch](https://github.com/JingMatrix/LSPatch)。不依赖模块，也不要求设备上装了模块。 |

Hook 只会装在抖音里：主进程，以及少数功能声明过的非隔离子进程（小程序、代码热更新）。

## 许可证

仓库按目录分两种许可证：

| 目录 | 许可证 | 原因 |
| --- | --- | --- |
| `apps/patcher`（NukePatcher） | [GPL-3.0](apps/patcher/LICENSE) | 它内置 LSPatch（GPL-3.0） |
| 其余：模块、`core`、`sdk`、`tools` | [MIT](LICENSE) | |

版权归 dartcv，见 [NOTICE](NOTICE)。模块和修补器是各自独立的 APK，修补器只是把模块当文件嵌进目标应用，这属于并列分发，不改变各自的许可证。

模块的原生库静态链接了 LSPlant 和 DexBuilder（LGPL-3.0）。按 LGPL 的要求，你可以替换这两个库并重新链接：`python3 tools/build_native.py --export-relink <目录>` 会把重新链接所需的目标文件和脚本导出到那个目录，细节见 [native 说明](apps/module/src/main/cpp/README.md)。其余第三方组件的许可证文本在各应用的 `src/main/resources/third-party` 目录。

## 免责声明

本项目与抖音、字节跳动没有任何关联，也未获其认可。修改应用可能违反其服务条款，请只在自己的设备上、自担风险使用。

## 致谢

NukeApp-OSS 站在这些开源项目之上，感谢它们的作者：

- 界面与设计：[QAuxiliary](https://github.com/cinit/QAuxiliary)（cinit）。模块主界面的设计参考了它。
- 注入与 Hook：[LSPlant](https://github.com/LSPosed/LSPlant) 和 [DexBuilder](https://github.com/LSPosed/DexBuilder)（LSPosed）、[Dobby](https://github.com/jmpews/Dobby)（jmpews）、[xDL](https://github.com/hexhacking/xDL)（hexhacking）、[Zygisk 示例模块](https://github.com/topjohnwu/zygisk-module-sample)的 API 头文件（topjohnwu）、Xposed API 与 libxposed。
- 修补：[LSPatch](https://github.com/JingMatrix/LSPatch)（JingMatrix 的分支）。
- 查找与反射：[DexKit](https://github.com/LuckyPray/DexKit)（LuckyPray）、[KavaRef](https://github.com/HighCapable/KavaRef)（HighCapable）。
- 脚本：[QuickJS](https://bellard.org/quickjs/) 和 [quickjs-kt](https://github.com/dokar3/quickjs-kt)（dokar3）。
- 其他：[parallel-hashmap](https://github.com/greg7mdp/parallel-hashmap)（greg7mdp）、Silk-Codec-Android、AndroidHiddenApiBypass（LSPosed）、Jetpack Compose。

## Star History

[![Star History Chart](https://api.star-history.com/svg?repos=yuhengqin/NukeApp-OSS&type=Date)](https://star-history.com/#yuhengqin/NukeApp-OSS&Date)
