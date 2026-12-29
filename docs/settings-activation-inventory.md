# 设置生效清单

[重构方案与验收要求](settings-activation-plan.md) · [独立开关](#batch-2) · [规则与数据](#batch-3) · [界面与播放](#batch-4) · [任务与服务](#batch-5) · [进程边界](#batch-6)

基线为 `dev` 的 `4670eb1`。共 122 个功能 ID 和 49 个功能下的 128 个配置键。F 编号指功能，O 编号指单个配置键。编号按[设置标签表](../apps/module/src/main/kotlin/io/github/nuke/oss/ui/hostsettings/HostFeatureLabels.kt)中的原始顺序分配，按实施批次展示。跨行检索可使用功能 ID 或 `功能ID/配置键`。源文件链接指向工作树，行号按基线标注，功能行对应安装或创建入口，配置行对应选项定义。

**六批已实施，250 项策略与 `2d0d364` 的注册表逐项匹配。** 表内保留原改造要求和验收边界，实际测试及未覆盖部分见[本轮验收](settings-activation-plan.md#acceptance)。三个快捷入口共用一项单选配置。主题、保存目录、分享面板选图、脚本、MCP 端口与令牌、连播按钮的手动状态等独立通道不重复计数。

动态生效以功能已启用、所需目标已适配、当前运行代有效为前提。总开关关闭时只保存参数。下次事件、新数据或重绑、刷新当前界面、安全交接均不要求重启。依条件生效需按新旧值判定。暂留重启表示恢复路径通过验证前沿用重启。需重启宿主和需新进程分别列出作用范围。关闭从下一次符合条件的操作开始交还宿主，无法撤回已发送请求或已完成的操作。

| 目标 | 下次事件 | 新数据或重绑 | 刷新当前界面 | 安全交接 | 依条件生效 | 暂留重启 | 需重启宿主 | 需新进程 | 合计 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 功能 | 37 | 50 | 11 | 11 | 4 | 3 | 2 | 4 | 122 |
| 配置 | 16 | 58 | 22 | 21 | 2 | 8 | 1 | 0 | 128 |

<a id="batch-2"></a>

## 第 2 批　独立功能开关

### 功能（31）

| 编号 | 分类 · 功能 | 功能 ID | 生效时机 | 改造要求和验收边界 | 基线源码 |
|---|---|---|---|---|---|
| F004 | 手势与操作 · 禁用双击点赞 | `DisableDoubleTapDigg` | 下次事件 | 下次双击。只撤自己的点赞拦截，保留打开评论的订阅。 | [DisableDoubleTapDigg.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/DisableDoubleTapDigg.kt) L24 |
| F005 | 手势与操作 · 双击打开评论 | `DoubleTapOpenComment` | 下次事件 | 下次双击，用当次作品打开评论。和禁用点赞使用不同方法，验证两种开关顺序。 | [DoubleTapOpenComment.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/DoubleTapOpenComment.kt) L24 |
| F006 | 播放控制 · 播放结束自动暂停 | `PauseOnPlaybackCompleted` | 下次事件 | 下次播放完成。撤销暂停时同时释放完成事件优先权，不能与连播同时翻页。 | [PauseOnPlaybackCompleted.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/PauseOnPlaybackCompleted.kt) L26 |
| F007 | 播放控制 · 阻止切回前台自动播放 | `BlockForegroundPlaybackResume` | 下次事件 | 下次应用回到前台。已经恢复的播放不追溯。 | [BlockForegroundPlaybackResume.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/BlockForegroundPlaybackResume.kt) L25 |
| F008 | 视频页面 · 隐藏头像关注按钮 | `HideFeedAvatarFollow` | 新数据或重绑 | 下次头像按钮绑定。交还宿主真实关注状态，不改已完成的关注操作。 | [HideFeedAvatarFollow.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideFeedAvatarFollow.kt) L25 |
| F009 | 应用与系统 · 屏蔽检测更新 | `DisableUpdateChecks` | 下次事件 | 下次空闲更新请求。已发请求不撤回，启动时已经执行的检查不重放。 | [DisableUpdateChecks.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/DisableUpdateChecks.kt) L18 |
| F011 | 推荐流 · 返回首页不刷新视频 | `KeepFeedOnReturn` | 下次事件 | 下次返回首页时的刷新判断。已刷新的列表不回放。 | [FixedResultFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/FixedResultFeatures.kt) L26 |
| F012 | 推荐流 · 不跳过变为非公开的视频 | `KeepUnavailableVideo` | 下次事件 | 下次宿主判断是否跳过失效作品。已移除的条目不补回。 | [FixedResultFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/FixedResultFeatures.kt) L28 |
| F013 | 播放控制 · 受版权限制的作品后台播放 | `AllowUncopyrightedBackgroundPlay` | 下次事件 | 下次后台播放资格判断。当前播放状态由宿主重新判定。 | [FixedResultFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/FixedResultFeatures.kt) L31 |
| F015 | 广告 · 跳过开屏广告 | `SkipSplashAd` | 下次事件 | 下次出现开屏页。已显示的页面不追处理，只有冷启动才展示时要等下次启动才能观察。 | [SkipSplashAd.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/ads/SkipSplashAd.kt) L33 |
| F016 | 隐私 · 隐身访问主页 | `HideProfileVisits` | 下次事件 | 下一次主页访问。既往记录不追回，开启前已发出的请求不受影响。 | [FixedResultFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/FixedResultFeatures.kt) L38 |
| F017 | 分享与转发 · 去除转发数量限制 | `LiftForwardLimit` | 下次事件 | 下次转发上限查询，已打开的选择器可能要重开。验证与强制转发独立。 | [FixedResultFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/FixedResultFeatures.kt) L39 |
| F020 | 隐私 · 不上报正在输入 | `BlockTypingStatusUpload` | 下次事件 | 下一次输入状态上报。关闭不补发拦截期间的事件。 | [FixedResultFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/FixedResultFeatures.kt) L40 |
| F023 | 消息 · 移除消息页顶部好友 | `HideMessageTopFriends` | 新数据或重绑 | 下次消息列表刷新。让适配器重新计算条数，旧布局不能直接视作已恢复。 | [HideMessageTopFriends.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/HideMessageTopFriends.kt) L25 |
| F025 | 消息 · 保留仅看一次消息 | `KeepViewOnceMessages` | 下次事件 | 下次消息状态判断。只管后续事件，无法还原已删除或已失效的内容。 | [KeepViewOnceMessages.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/KeepViewOnceMessages.kt) L26 |
| F026 | 评论 · 复制评论去掉作者名 | `CleanCommentCopy` | 下次事件 | 下次复制评论。既有剪贴板内容不改。 | [CleanCommentCopy.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CleanCommentCopy.kt) L33 |
| F027 | 应用与系统 · 允许相册二维码扫码 | `AllowAlbumQrScan` | 下次事件 | 下次相册扫码判断。已完成的识别不重试，保留构造参数原值。 | [AllowAlbumQrScan.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/AllowAlbumQrScan.kt) L26 |
| F028 | 应用与系统 · 直接打开第三方链接 | `OpenExternalLinks` | 下次事件 | 下一次链接加载，当前页面不跳转、不重载。 | [OpenExternalLinks.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/OpenExternalLinks.kt) L20 |
| F029 | 推荐流 · 屏蔽相关推荐 | `HideRelatedRecommendations` | 下次事件 | 下次点击视频描述时拦截相关推荐面板的打开操作，保留普通文案展开和首页双列推荐。 | [HideRelatedRecommendations.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideRelatedRecommendations.kt) L28 |
| F041 | 播放控制 · 始终显示进度条 | `AlwaysShowProgress` | 下次事件 | 下次判断是否显示进度条。需等布局更新才能看到，不重置当前播放。 | [AlwaysShowProgress.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/AlwaysShowProgress.kt) L25 |
| F048 | 分享与转发 · 分享链接净化 | `CleanShareLink` | 下次事件 | 下次复制分享链接。已写入剪贴板的文本保留。 | [CleanShareLink.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/CleanShareLink.kt) L40 |
| F058 | 分享与转发 · 强制转发 | `AllowAnyForward` | 新数据或重绑 | 下次生成消息转发菜单。已有菜单重开后再判断，不重放任何转发。 | [AllowAnyForward.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/AllowAnyForward.kt) L26 |
| F081 | 评论 · 零评论不弹输入框 | `BlockEmptyCommentInput` | 下次事件 | 下次零评论自动弹输入框时判断。已打开的键盘不强制关闭。 | [BlockEmptyCommentInput.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/BlockEmptyCommentInput.kt) L31 |
| F090 | 评论 · 隐藏评论区相关搜索 | `HideCommentSearch` | 新数据或重绑 | 下次构建评论搜索条。已有页面重开并实际重建才反映变化。 | [HideCommentSearch.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/HideCommentSearch.kt) L24 |
| F097 | 应用与系统 · 屏蔽通知权限弹窗 | `BlockNotificationPrompts` | 下次事件 | 下次通知提示或单项权限请求。已拦截请求仍须完成一次回调，不改系统授权。 | [BlockNotificationPrompts.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/BlockNotificationPrompts.kt) L44 |
| F099 | 分享与转发 · 解除图文复制限制 | `AllowCaptionCopy` | 下次事件 | 下次图文复制资格判断。已打开的菜单需要重开。 | [FixedResultFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/FixedResultFeatures.kt) L36 |
| F100 | 分享与转发 · 视频无水印下载 | `DownloadOriginalVideo` | 下次事件 | 下次获取视频下载地址。正在保存的任务沿用原地址。 | [DownloadOriginals.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/DownloadOriginals.kt) L29 |
| F102 | 评论 · 评论图片无水印 | `CommentOriginalImage` | 下次事件 | 下次读取评论图片地址。已启动保存的文件不重新处理。 | [DownloadOriginals.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/DownloadOriginals.kt) L141 |
| F107 | 推荐流 · 解除听抖音内容过滤 | `BypassListenFilter` | 下次事件 | 下次听抖音过滤调用。已生成的列表需重新加载。 | [CommentMediaSave.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/CommentMediaSave.kt) L107 |
| F111 | 消息 · 自动勾选原图 | `AutoOriginalMedia` | 新数据或重绑 | 下次初始化相册或绑定电商选图页。已打开页面保留用户手动选择。 | [AutoOriginalMedia.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/AutoOriginalMedia.kt) L43 |
| F113 | 应用与系统 · 隐藏青少年模式弹窗 | `HideTeenModeDialog` | 下次事件 | 下一次尝试展示提示时判断，不主动关闭当前弹窗。若只在启动触发，则等下一次启动观察。 | [SimplifyHostFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/SimplifyHostFeatures.kt) L62 |

<a id="batch-3"></a>

## 第 3 批　规则与数据

### 功能（29）

| 编号 | 分类 · 功能 | 功能 ID | 生效时机 | 改造要求和验收边界 | 基线源码 |
|---|---|---|---|---|---|
| F010 | 画质与缓存 · 保持高画质模式 | `ForceHighVideoQuality` | 下次事件 | 下次画质读写。停止强制后交还宿主，已写的画质可能保持到再次选择。 | [ForceHighVideoQuality.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/ForceHighVideoQuality.kt) L19 |
| F014 | 广告 · 去除短剧广告 | `RemoveShortDramaAds` | 新数据或重绑 | 下次取得全新剧集列表。对副本做过滤，关闭后重新获取被移除的项目。 | [SkipShortDramaAds.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/ads/SkipShortDramaAds.kt) L27 |
| F019 | 隐私 · 不上报已读状态 | `BlockReadStatusUpload` | 下次事件 | 下一次已读判断。模式和名单整组切换，限定范围时须能定位会话。已发送回执不追回。 | [BlockReadStatusUpload.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/BlockReadStatusUpload.kt) L54 |
| F021 | 消息 · 移除聊天底部表情 | `HideChatQuickEmoji` | 新数据或重绑 | 下次表情列表加载。避免清空宿主共享列表，关闭后重取原始列表。 | [HideChatQuickEmoji.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/HideChatQuickEmoji.kt) L26 |
| F022 | 消息 · 显示隐藏表情 | `ShowHiddenEmoji` | 新数据或重绑 | 下次表情数据刷新。避免永久修改隐藏字段，关闭后恢复宿主提供的标识。 | [ShowHiddenEmoji.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/ShowHiddenEmoji.kt) L25 |
| F033 | 播放控制 · 自定义播放倍速 | `CustomPlaybackSpeed` | 下次事件 | 下次播放器准备。切回跟随抖音时停止改写，正在播放的视频不强制改速。 | [CustomPlaybackSpeed.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/CustomPlaybackSpeed.kt) L29 |
| F034 | 画质与缓存 · 离线缓存数量 | `OfflineCacheCount` | 下次事件 | 下次缓存上限查询。零值透传，非零到零须撤原固定返回值，已排队下载不变。 | [OfflineCacheCount.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/OfflineCacheCount.kt) L26 |
| F035 | 弹幕 · 弹幕屏蔽词 | `DanmakuBlockWords` | 新数据或重绑 | 下次下发弹幕配置。对原词表副本合并，删词、清空或关闭不能污染宿主词表。 | [DanmakuBlockWords.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/DanmakuBlockWords.kt) L31 |
| F037 | 推荐流 · 过滤视频流内容 | `FilterFeedVideos` | 新数据或重绑 | 下一批推荐结果。整批共享一份过滤规则，放宽条件不补已过滤项目。保留单条豁免。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L214 |
| F038 | 个人主页 · 精简个人主页 Tab | `TrimProfileTabs` | 新数据或重绑 | 下次构建个人主页标签。沿用列表副本，重开主页后核对原有标签和选中位置。 | [TrimProfileTabs.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/navigation/TrimProfileTabs.kt) L29 |
| F039 | 视频页面 · 隐藏头像光环 | `HideAvatarRings` | 新数据或重绑 | 下次绘制或绑定头像。按两个选项重算目标，直播间 ID 不能永久改写。 | [HideAvatarRings.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideAvatarRings.kt) L40 |
| F040 | 视频页面 · 精简长按面板 | `TrimLongPressPanel` | 新数据或重绑 | 下次构建长按面板。分组与条目从同一份原始菜单复制，复用旧面板时不叠加删除。 | [TrimLongPressPanel.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/TrimLongPressPanel.kt) L37 |
| F042 | 视频页面 · 显示精确数量 | `ShowPreciseCounts` | 下次事件 | 普通计数等下次格式化，直播人数等新统计。按选项装卸两路，避免残留改写文本。 | [ShowPreciseCounts.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/ShowPreciseCounts.kt) L47 |
| F043 | 播放控制 · 竖屏视频尺寸 | `PortraitVideoSize` | 新数据或重绑 | 下次计算视频尺寸。等待切换作品或重新布局，关闭后交回宿主计算。 | [PortraitVideoSize.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/PortraitVideoSize.kt) L63 |
| F045 | 分享与转发 · 隐藏分享页面菜单 | `TrimSharePanel` | 新数据或重绑 | 下次生成分享操作列表。复制列表后过滤，关闭后重开面板须能恢复所有原项。 | [TrimSharePanel.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/TrimSharePanel.kt) L32 |
| F050 | 画质与缓存 · 设置视频清晰度 | `SetVideoQuality` | 新数据或重绑 | 下一批未改写的码率数据。保留原始候选档或复制模型，再选档不能依赖已经改写的地址。 | [SetVideoQuality.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/SetVideoQuality.kt) L70 |
| F055 | 推荐流 · 长视频提醒 | `LongVideoNotice` | 下次事件 | 下次真实切换作品。保留首次事件判断，改阈值不能重新吞掉一条切换事件。 | [LongVideoNotice.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/LongVideoNotice.kt) L31 |
| F060 | 手势与操作 · 阻止一些事件 | `ConfirmBeforeActions` | 下次事件 | 下次命中选中的操作。按选择集增减目标，已弹出的确认框须取消或只完成一次。 | [ConfirmBeforeActions.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/ConfirmBeforeActions.kt) L83 |
| F063 | 聊天玩法 · 自定义聊天气泡 | `CustomChatBubble` | 新数据或重绑 | 下次读取消息气泡扩展。返回隔离副本，关闭后恢复宿主气泡，不改写原消息。 | [CustomChatBubble.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/CustomChatBubble.kt) L27 |
| F064 | 聊天玩法 · 自定义火花天数 | `CustomStreakDays` | 新数据或重绑 | 下次火花渲染。预解析会话映射，去掉覆盖项时恢复宿主天数及标签。 | [CustomStreakDays.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/CustomStreakDays.kt) L47 |
| F065 | 个人主页 · 打开主页不跳转到其他 Tab | `KeepProfileTab` | 新数据或重绑 | 下次进入作者主页。限制在跳转判断期间，不永久把原模型标志清零。 | [KeepProfileTab.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/navigation/KeepProfileTab.kt) L32 |
| F079 | 评论 · 按关键词屏蔽评论 | `FilterComments` | 新数据或重绑 | 下批评论加载。过滤副本，清空词表后刷新拿回被过滤的行，不承诺恢复缓存中已删项。 | [FilterComments.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/FilterComments.kt) L36 |
| F080 | 评论 · 评论显示性别 | `ShowCommentGender` | 新数据或重绑 | 下次绑定评论属地。保留原字段，防止同一对象反复追加或关闭后残留后缀。 | [ShowCommentGender.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/ShowCommentGender.kt) L42 |
| F085 | 评论 · 评论精确时间 | `CommentPreciseTime` | 下次事件 | 下次格式化评论时间，先验证格式。现有文字在行重绑时刷新。 | [CommentPreciseTime.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CommentPreciseTime.kt) L34 |
| F089 | 评论 · 精简评论长按面板 | `TrimCommentPanel` | 新数据或重绑 | 下次构建评论长按菜单。从原始菜单副本过滤，复用面板须可恢复被隐藏项。 | [TrimCommentPanel.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/TrimCommentPanel.kt) L39 |
| F091 | 评论 · 隐藏评论区标签页 | `HideCommentTabs` | 新数据或重绑 | 下次计算评论标签可见性。清空规则时交给宿主，缓存标签等面板重新构建。 | [HideCommentTabs.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/HideCommentTabs.kt) L38 |
| F093 | 弹幕 · 彩色弹幕 | `ColorfulDanmaku` | 新数据或重绑 | 新弹幕样式生成时生效。既有样式需重建或还原原色，避免反复使用同一已染色对象。 | [ColorfulDanmaku.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/ColorfulDanmaku.kt) L68 |
| F095 | 评论 · 评论蓝字 / 位置 | `CustomCommentStyle` | 下次事件 | 下次新发评论读取策略。重新核对账号及样式依赖，不追改已提交内容。 | [CustomCommentStyle.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CustomCommentStyle.kt) L44 |
| F098 | 分享与转发 · 解除本地下载限制 | `AllowFeedDownloads` | 新数据或重绑 | 下次新作品下载资格计算。避免原地修改共享权限对象，关闭对已有缓存不作立即恢复承诺。 | [AllowFeedDownloads.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/AllowFeedDownloads.kt) L33 |

### 配置（52）

| 编号 | 所属功能 · 配置 | 功能 ID / 键 | 生效时机 | 改造要求和验收边界 | 基线源码 |
|---|---|---|---|---|---|
| O003 | 自定义播放倍速 · 倍速 | `CustomPlaybackSpeed/speed` | 下次事件 | 下次 prepare 读取倍速。“跟随抖音”与指定倍速互切要覆盖此前未安装 Hook 的情况。 | [CustomPlaybackSpeed.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/CustomPlaybackSpeed.kt) L56 |
| O004 | 离线缓存数量 · 数量 | `OfflineCacheCount/count` | 下次事件 | 下次缓存页查询。0 表示跟随宿主，跨零切换须增减订阅。 | [OfflineCacheCount.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/OfflineCacheCount.kt) L34 |
| O005 | 弹幕屏蔽词 · 屏蔽词 | `DanmakuBlockWords/words` | 新数据或重绑 | 下一份原始弹幕配置。清空或删词需从宿主原始词表重建，不能在旧结果上继续追加。 | [DanmakuBlockWords.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/DanmakuBlockWords.kt) L62 |
| O007 | 过滤视频流内容 · 广告 | `FilterFeedVideos/ads` | 新数据或重绑 | 下一批结果按广告标记过滤。全部规则关闭时可撤销列表订阅。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O008 | 过滤视频流内容 · AI 生成的视频 | `FilterFeedVideos/ai` | 新数据或重绑 | 下一批结果读取 AI 标记，与广告和类型规则使用同一快照。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O009 | 过滤视频流内容 · 直播 | `FilterFeedVideos/live` | 新数据或重绑 | 下一批结果按直播类型过滤。已进入的直播不退出。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O010 | 过滤视频流内容 · 基础类型视频 | `FilterFeedVideos/plain-videos` | 新数据或重绑 | 下一批结果匹配基础视频类型，已加载作品不反向补删。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O011 | 过滤视频流内容 · 图文 | `FilterFeedVideos/images` | 新数据或重绑 | 下一批结果。须具备 AWEME_KIND，排除文字、笔记与实况，首次开启要更新依赖。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O012 | 过滤视频流内容 · 动图 | `FilterFeedVideos/live-photos` | 新数据或重绑 | 下一批结果。须具备 AWEME_KIND，分清实况与普通图文。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O013 | 过滤视频流内容 · 音乐推广 | `FilterFeedVideos/music-promo` | 新数据或重绑 | 下一批结果按音乐推广类型过滤。已缓存项目等刷新。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O014 | 过滤视频流内容 · 全景视频 | `FilterFeedVideos/panorama` | 新数据或重绑 | 下一批结果读取全景标记，保留单条列表。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O015 | 过滤视频流内容 · 来自西瓜视频 | `FilterFeedVideos/xigua` | 新数据或重绑 | 下一批结果按外部视频来源及作品类型过滤。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O016 | 过滤视频流内容 · 限时日常 | `FilterFeedVideos/story` | 新数据或重绑 | 下一批结果按限时日常标记过滤，不改当前正在播放的作品。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O017 | 过滤视频流内容 · 文章 | `FilterFeedVideos/articles` | 新数据或重绑 | 下一批结果按文章标记过滤。与文字类型各自判定。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O018 | 过滤视频流内容 · 文字类型视频 | `FilterFeedVideos/text-posts` | 新数据或重绑 | 下一批结果。按 AWEME_KIND 的文字分类匹配，缺失依赖先提示适配。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L133 |
| O019 | 过滤视频流内容 · 最少点赞数 | `FilterFeedVideos/min-likes` | 新数据或重绑 | 下一批按点赞下限过滤，与上限整组替换，0 取消下限。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L134 |
| O020 | 过滤视频流内容 · 最多点赞数 | `FilterFeedVideos/max-likes` | 新数据或重绑 | 下一批按点赞上限过滤，边界值保留，0 取消上限。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L134 |
| O021 | 过滤视频流内容 · 最少评论数 | `FilterFeedVideos/min-comments` | 新数据或重绑 | 下一批按评论下限过滤，与上限同版，统计缺失沿用原规则。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L134 |
| O022 | 过滤视频流内容 · 最多评论数 | `FilterFeedVideos/max-comments` | 新数据或重绑 | 下一批按评论上限过滤，边界值保留，0 取消上限。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L134 |
| O023 | 过滤视频流内容 · 最少收藏数 | `FilterFeedVideos/min-collects` | 新数据或重绑 | 下一批按收藏下限过滤，与上限同版，0 取消下限。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L134 |
| O024 | 过滤视频流内容 · 最多收藏数 | `FilterFeedVideos/max-collects` | 新数据或重绑 | 下一批按收藏上限过滤，边界值保留，0 取消上限。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L134 |
| O025 | 过滤视频流内容 · 最少转发数 | `FilterFeedVideos/min-shares` | 新数据或重绑 | 下一批按转发下限过滤，不单独发布一半区间。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L134 |
| O026 | 过滤视频流内容 · 最多转发数 | `FilterFeedVideos/max-shares` | 新数据或重绑 | 下一批按转发上限过滤，边界值保留，0 取消上限。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L134 |
| O027 | 过滤视频流内容 · 最少时长（秒） | `FilterFeedVideos/min-seconds` | 新数据或重绑 | 下一批按整秒下限过滤，沿用毫秒转整秒的规则。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L134 |
| O028 | 过滤视频流内容 · 最多时长（秒） | `FilterFeedVideos/max-seconds` | 新数据或重绑 | 下一批按整秒上限过滤，与下限同版，0 取消上限。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L134 |
| O029 | 过滤视频流内容 · 标题包含这些词则过滤 | `FilterFeedVideos/title-contains` | 新数据或重绑 | 下一批使用规范化后的包含词表，任一命中即过滤。清空后停止该规则。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L136 |
| O030 | 过滤视频流内容 · 标题缺少这些词则过滤 | `FilterFeedVideos/title-missing` | 新数据或重绑 | 下一批使用必含词表，缺任一词即过滤。与包含词表整组替换。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L136 |
| O031 | 过滤视频流内容 · 过滤发布早于（天）的视频 | `FilterFeedVideos/older-than-days` | 新数据或重绑 | 下一批按较早发布时间过滤。0 关闭，未知发布时间沿用现有豁免。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L137 |
| O032 | 过滤视频流内容 · 过滤最近（天）内发布的视频 | `FilterFeedVideos/newer-than-days` | 新数据或重绑 | 下一批按最近天数过滤。与早于天数一起生效，不回溯列表。 | [FilterFeedVideos.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/FilterFeedVideos.kt) L137 |
| O033 | 精简个人主页 Tab · 要移除的 Tab | `TrimProfileTabs/hidden` | 新数据或重绑 | 主页标签下次构建时用新列表。隐藏与恢复均从宿主原始列表计算。 | [TrimProfileTabs.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/navigation/TrimProfileTabs.kt) L56 |
| O034 | 隐藏头像光环 · 日常光环 | `HideAvatarRings/daily` | 下次事件 | 下次日常光环显示判断。独立装卸对应方法，不能影响直播路径。 | [HideAvatarRings.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideAvatarRings.kt) L82 |
| O035 | 隐藏头像光环 · 直播光环 | `HideAvatarRings/live` | 新数据或重绑 | 下次头像绑定。禁止永久清零直播间字段，关闭须能恢复真实状态。 | [HideAvatarRings.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideAvatarRings.kt) L82 |
| O036 | 精简长按面板 · 要隐藏的分组 | `TrimLongPressPanel/hidden-modules` | 新数据或重绑 | 下次长按菜单生成。先复制分组容器再过滤，不删原始缓存。 | [TrimLongPressPanel.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/TrimLongPressPanel.kt) L81 |
| O037 | 精简长按面板 · 要隐藏的条目 | `TrimLongPressPanel/hidden-items` | 新数据或重绑 | 下次长按菜单生成。对子列表也做隔离，分组与条目使用同一版配置。 | [TrimLongPressPanel.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/TrimLongPressPanel.kt) L81 |
| O038 | 显示精确数量 · 点赞、评论与转发 | `ShowPreciseCounts/counts` | 下次事件 | 下次计数格式化。增减普通格式化订阅，已画出的数字等重绑。 | [ShowPreciseCounts.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/ShowPreciseCounts.kt) L104 |
| O039 | 显示精确数量 · 直播间人数 | `ShowPreciseCounts/live` | 新数据或重绑 | 下次收到直播统计数据。重建展示文本，关闭时避免保留已改写的字段。 | [ShowPreciseCounts.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/ShowPreciseCounts.kt) L104 |
| O040 | 隐藏分享页面菜单 · 隐藏的操作 | `TrimSharePanel/hidden` | 新数据或重绑 | 下次生成分享面板操作。使用新列表，重开后能恢复取消隐藏的操作。 | [TrimSharePanel.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/TrimSharePanel.kt) L61 |
| O041 | 竖屏视频尺寸 · 方式 | `PortraitVideoSize/mode` | 新数据或重绑 | 下次作品尺寸计算或布局重建。关闭恢复宿主计算，不强行变形当前帧。 | [PortraitVideoSize.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/PortraitVideoSize.kt) L95 |
| O042 | 设置视频清晰度 · 清晰度 | `SetVideoQuality/level` | 新数据或重绑 | 下次取得完整码率候选再选档。保留原始尺寸和链接，不能从已覆盖数据降档或升档。 | [SetVideoQuality.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/SetVideoQuality.kt) L166 |
| O043 | 设置视频清晰度 · 长于此时长不设置（秒） | `SetVideoQuality/skip-longer-than` | 新数据或重绑 | 下一批按时长筛选，超出不改，0 解除限制。与清晰度整组读取。 | [SetVideoQuality.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/SetVideoQuality.kt) L167 |
| O044 | 设置视频清晰度 · 文件大于此大小不设置（MB） | `SetVideoQuality/skip-larger-than` | 新数据或重绑 | 下一批按所选档位的文件大小判断，0 解除限制。不得用覆盖后的大小判断原档。 | [SetVideoQuality.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/SetVideoQuality.kt) L168 |
| O047 | 长视频提醒 · 最短时长（分钟） | `LongVideoNotice/minutes` | 下次事件 | 下一次切换作品使用新阈值，保留首条去重状态，不能每改一次就再跳过一条。 | [LongVideoNotice.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/LongVideoNotice.kt) L43 |
| O059 | 评论精确时间 · 时间格式 | `CommentPreciseTime/pattern` | 下次事件 | 下次格式化读取新模式，非法格式在保存前拒绝。已有文字待行重绑。 | [CommentPreciseTime.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CommentPreciseTime.kt) L54 |
| O066 | 阻止一些事件 · 二次确认的操作 | `ConfirmBeforeActions/events` | 下次事件 | 下次点击按新操作集合判断。先解析新增目标，移除失效入口，旧确认不得重复执行。 | [ConfirmBeforeActions.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/ConfirmBeforeActions.kt) L185 |
| O071 | 自定义聊天气泡 · 气泡 ID | `CustomChatBubble/bubble-id` | 新数据或重绑 | 下次读取含气泡的消息扩展。空 ID 取消覆盖，不能把样式写回共享消息。 | [CustomChatBubble.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/CustomChatBubble.kt) L56 |
| O072 | 自定义火花天数 · 火花天数 | `CustomStreakDays/days` | 新数据或重绑 | 先完整解析会话与通配映射，下一次渲染应用。错误行拒绝整批修改，不能半套生效。 | [CustomStreakDays.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/CustomStreakDays.kt) L71 |
| O079 | 不上报已读状态 · 生效范围 | `BlockReadStatusUpload/mode` | 下次事件 | 下次已读操作。全部、黑名单、白名单切换时同步准备会话定位能力，不能暂时放开上报。 | [BlockReadStatusUpload.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/BlockReadStatusUpload.kt) L86 |
| O080 | 不上报已读状态 · 会话 | `BlockReadStatusUpload/chats` | 下次事件 | 名单与模式同时切换，未识别会话按现有未列入规则处理。全部模式只保存名单。 | [BlockReadStatusUpload.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/BlockReadStatusUpload.kt) L87 |
| O112 | 按关键词屏蔽评论 · 屏蔽词 | `FilterComments/words` | 新数据或重绑 | 下一批评论按新词表过滤。空表撤销订阅，刷新后可返回之前隐藏的评论。 | [FilterComments.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/FilterComments.kt) L81 |
| O115 | 精简评论长按面板 · 隐藏的条目 | `TrimCommentPanel/hidden` | 新数据或重绑 | 下次评论长按菜单生成，使用原始列表副本。取消隐藏后重开能恢复对应项。 | [TrimCommentPanel.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/TrimCommentPanel.kt) L74 |
| O116 | 隐藏评论区标签页 · 页面类型 | `HideCommentTabs/page-types` | 新数据或重绑 | 下次面板重新计算相应页面类型时生效，清空恢复宿主显示决定。 | [HideCommentTabs.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/HideCommentTabs.kt) L67 |
| O117 | 评论蓝字 / 位置 · 样式 | `CustomCommentStyle/style` | 下次事件 | 下次构造新评论请求时按样式执行。需要账号时重新取当前账号，已发评论不改。 | [CustomCommentStyle.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CustomCommentStyle.kt) L122 |

<a id="batch-4"></a>

## 第 4 批　界面、手势和播放

### 功能（39）

| 编号 | 分类 · 功能 | 功能 ID | 生效时机 | 改造要求和验收边界 | 基线源码 |
|---|---|---|---|---|---|
| F001 | 插件入口 · 视频右侧入口 | `SettingsVideoEntry` | 刷新当前界面 | 右栏可定位时挂接，否则等其构造。切换成功再撤掉旧入口，首次引导只消费一次。 | [SettingsShortcuts.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/settings/SettingsShortcuts.kt) L35 |
| F002 | 插件入口 · 首页侧边栏入口 | `SettingsSidebarEntry` | 刷新当前界面 | 已挂载的侧栏补入按钮，否则等下次 attach。关闭时移除按钮和布局监听。 | [SettingsShortcuts.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/settings/SettingsShortcuts.kt) L65 |
| F003 | 插件入口 · 长按底栏“我” | `SettingsProfileEntry` | 刷新当前界面 | 找到“我”标签后接管长按，切走恢复原监听。标签被隐藏时保持备用入口并提示。 | [SettingsShortcuts.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/settings/SettingsShortcuts.kt) L89 |
| F024 | 消息 · 移除聊天特效 | `DisableChatEffects` | 新数据或重绑 | 下次新建聊天特效组件。已初始化或跳过的组件要随页面重建。 | [DisableChatEffects.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/DisableChatEffects.kt) L26 |
| F030 | 消息 · 阻止消息撤回 | `PreventMessageRecall` | 新数据或重绑 | 撤回判断从下一条开始，标记需重绑聊天行。保留进程内记录，撤掉旧背景及监听。 | [PreventMessageRecall.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/PreventMessageRecall.kt) L50 |
| F046 | 分享与转发 · 作品下载 | `DownloadPost` | 新数据或重绑 | 下次绑定分享面板。关闭撤入口、取消待选面板，已交付的文件保存可完成。 | [DownloadPost.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/DownloadPost.kt) L28 |
| F047 | 分享与转发 · 快捷复制直链 | `CopyMediaLinks` | 新数据或重绑 | 下一次分享面板绑定。注销旧点击回调，已复制的地址不改。 | [CopyMediaLinks.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/CopyMediaLinks.kt) L24 |
| F049 | 推荐流 · 自动连播 | `KeepAutoplayOn` | 依条件生效 | 模块方案等新的播放上下文。宿主方案依赖 ViewModel 构造，涉及它的切换先重启。页面按钮仍可即时切换。 | [KeepAutoPlayOn.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/KeepAutoPlayOn.kt) L89 |
| F054 | 布局与显示 · 隐藏状态栏 | `HideStatusBar` | 刷新当前界面 | 确认播放状态及窗口后重算。撤销旧延迟显示任务，和净屏各自释放自己的隐藏请求。 | [HideStatusBar.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/HideStatusBar.kt) L31 |
| F057 | 播放控制 · 进度条添加时间 | `ProgressTime` | 刷新当前界面 | 已有进度条等有效播放进度，找不到则等绑定。暂停时重新开启不显示虚假的零时长，停用移除文字并取消排队任务。 | [ProgressTime.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/ProgressTime.kt) L34 |
| F059 | 广告 · 视频章节广告跳过 | `SkipChapterAds` | 下次事件 | 下次有效进度事件。先确认前台、作品和播放器，保留该作品已处理章节，避免重复跳转。 | [SkipChapterAds.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/ads/SkipChapterAds.kt) L66 |
| F061 | 布局与显示 · 沉浸小白条 | `TransparentNavigationBar` | 刷新当前界面 | 当前可验证窗口立即更新，失焦等恢复。撤销本功能请求时保留其他窗口效果。 | [TransparentNavigationBar.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/TransparentNavigationBar.kt) L22 |
| F062 | 视频页面 · 视频底部添加信息 | `VideoBottomInfo` | 新数据或重绑 | 底部信息行等布局绑定。先移除旧行和延迟任务；模板可按当前作品、进度重绘。 | [VideoBottomInfo.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/VideoBottomInfo.kt) L87 |
| F068 | 个人主页 · 主页作品封面添加信息 | `CoverInfo` | 新数据或重绑 | 下次封面绑定或刷新现有封面。取消旧任务，移除新增文字，恢复容器方向和原点赞状态。 | [CoverInfo.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/CoverInfo.kt) L70 |
| F069 | 视频页面 · 播放净屏 | `CleanMode` | 刷新当前界面 | 校验当前页面及播放状态再重算净屏，暂停或关闭恢复本功能改动，避免和透明度、状态栏相互覆盖。 | [CleanMode.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/CleanMode.kt) L39 |
| F070 | 视频页面 · 自定义控件透明度 | `ControlOpacity` | 刷新当前界面 | 定位当前播放页后重新计算透明度上限。恢复宿主最新值，处理全为 100% 及顶栏监听变化。 | [ControlOpacity.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/ControlOpacity.kt) L41 |
| F071 | 视频页面 · 隐藏视频主界面控件 | `HideVideoControls` | 新数据或重绑 | 普通控件可重扫，快速分享等下次绑定。关注按钮改为仅影响显示，不得把作者模型永久改为已关注。 | [HideVideoControls.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideVideoControls.kt) L56 |
| F072 | 视频页面 · 隐藏视频主界面控件（组件） | `HideFeedComponents` | 依条件生效 | 仅评论、分享按钮可按 View 恢复。涉及删除组件集合成员时先保留重启，直到能可靠重建组件树。 | [HideFeedComponents.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideFeedComponents.kt) L54 |
| F073 | 手势与操作 · 边缘长按倍速 | `LongPressSpeed` | 下次事件 | 下次完整手势，需已识别当前播放器。已有手势固定原规则，停用要释放定时器和本功能施加的倍速。 | [LongPressSpeed.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/LongPressSpeed.kt) L150 |
| F074 | 视频页面 · 右侧不喜欢按钮 | `AddDislikeButton` | 刷新当前界面 | 取得右栏及匹配作品后绑定，关闭移除按钮并使旧点击失效。不能把上一条作品留作操作目标。 | [AddDislikeButton.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/AddDislikeButton.kt) L130 |
| F075 | 消息 · 消息下方发送时间 | `MessageSendTime` | 新数据或重绑 | 新聊天适配器或补齐旧适配器关联后绑定。移除旧时间标签，复用行也须刷新颜色与文字。 | [MessageSendTime.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/MessageSendTime.kt) L38 |
| F076 | 消息 · 左滑回复消息 | `ReplyBySwipe` | 新数据或重绑 | 下次聊天页面建立手势关联。关闭先禁用旧手势，再移除触控代理，未完成手势不得触发回复。 | [ReplyBySwipe.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/ReplyBySwipe.kt) L74 |
| F077 | 消息 · 长按消息导航栏 | `MessageTabMenu` | 刷新当前界面 | 恢复消息标签视图后接管长按，找不到时等重新绑定。关闭菜单并还原原监听，既有操作不重复执行。 | [MessageTabMenu.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/MessageTabMenu.kt) L75 |
| F078 | 个人主页 · 作者主页复制按钮 | `AddAuthorInfoRow` | 新数据或重绑 | 下一次作者页绑定。增删复制按钮，清理延迟任务与监听，防止不同用户复用上一页数据。 | [AuthorInfoRow.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/AuthorInfoRow.kt) L90 |
| F082 | 评论 · 隐藏评论点赞/踩 | `HideCommentButtons` | 新数据或重绑 | 按状态字段赋值或评论行绑定生效，支持继承的绑定方法。返回时重新检查保留的评论列表，停用恢复原标志与可见性。 | [HideCommentButtons.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/HideCommentButtons.kt) L61 |
| F083 | 评论 · 评论区外观 | `CommentPanelLook` | 刷新当前界面 | 当前评论页可定位则重套样式，否则等创建或重置。关闭恢复原文字、背景及分享入口。 | [CommentPanelLook.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CommentPanelLook.kt) L64 |
| F086 | 评论 · 打开评论区暂停视频 | `PauseOnCommentOpen` | 下次事件 | 下一次评论打开且已识别播放器。关闭仅恢复由本功能暂停且仍属同一作品的播放。 | [PauseOnCommentOpen.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/PauseOnCommentOpen.kt) L42 |
| F087 | 评论 · 评论详情 | `CommentDetails` | 新数据或重绑 | 下次长按评论或打开分享面板。清理旧行、重试和失效点击，保留已有收藏文件。 | [CommentDetails.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CommentDetails.kt) L88 |
| F092 | 弹幕 · 弹幕详情 | `DanmakuMoreInfo` | 新数据或重绑 | 下次打开弹幕三点菜单时，在「复制该弹幕」下方显示「查看发送者主页」（有发送者 ID 时）和「弹幕详情」。详情直接显示可复制的 ID 和原始数据。关闭时恢复原菜单并移除新增行，旧点击不能执行。 | [DanmakuMoreInfo.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/DanmakuMoreInfo.kt) L47 |
| F094 | 消息 · 消息复读 | `RepeatMessage` | 新数据或重绑 | 聊天适配器和行重新绑定后显示复读按钮。关闭先阻断发送，移除按钮和布局监听，旧行点击不得发消息。 | [RepeatMessage.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/RepeatMessage.kt) L57 |
| F103 | 评论 · 保存语音评论 | `SaveCommentAudio` | 新数据或重绑 | 下次生成语音评论长按菜单。撤掉旧入口，已开始写文件的操作正常收尾。 | [CommentMediaSave.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/CommentMediaSave.kt) L46 |
| F104 | 评论 · 从详情页保存表情 | `SaveStickerDetail` | 新数据或重绑 | 下次表情详情绑定。关闭移除下载控件和点击监听，已开始的保存不打断。 | [SaveStickers.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/SaveStickers.kt) L71 |
| F105 | 评论 · 长按下载收藏表情 | `SaveFavoriteSticker` | 新数据或重绑 | 下次收藏表情菜单绑定。关闭移除按钮，恢复预览高度和旧监听。 | [SaveStickers.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/SaveStickers.kt) L71 |
| F106 | 评论 · 保存评论表情 | `SaveCommentEmoji` | 新数据或重绑 | 下次表情评论菜单生成。与语音保存独立撤销订阅，避免互相移除入口。 | [CommentMediaSave.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/CommentMediaSave.kt) L46 |
| F108 | 手势与操作 · 长按复制文本 | `LongPressCopy` | 新数据或重绑 | 按目标重新绑定。文案等下次长按，评论等重开菜单，签名要恢复长按属性。 | [ViewFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/ViewFeatures.kt) L69 |
| F109 | 视频页面 · 属地随机渐变 | `RandomLocationGradient` | 新数据或重绑 | 下次属地标签绑定时着色。关闭恢复原有文字及样式，不能删掉宿主已有的其他标记。 | [ViewFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/ViewFeatures.kt) L215 |
| F110 | 个人主页 · 保存他人头像 | `SaveOtherAvatar` | 新数据或重绑 | 下一次头像预览绑定。关闭取消进行中的长按识别，移除监听，已保存文件不受影响。 | [ViewFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/ViewFeatures.kt) L270 |
| F117 | 消息 · 消息防撤回2 | `PreventMessageRecall2` | 新数据或重绑 | 下次撤回指令开始处理，提示行在重绑后出现。停用前落盘已处理记录，解除监听，不能恢复既往指令。 | [PreventMessageRecall2.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/PreventMessageRecall2.kt) L86 |
| F118 | 分享与转发 · 查看视频详细字段 | `ShowVideoFields` | 新数据或重绑 | 下次分享面板绑定。关闭清理入口和详情弹层，已提交的文件写入可完成。 | [ShowVideoFields.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/ShowVideoFields.kt) L44 |

### 配置（47）

| 编号 | 所属功能 · 配置 | 功能 ID / 键 | 生效时机 | 改造要求和验收边界 | 基线源码 |
|---|---|---|---|---|---|
| O046 | 隐藏状态栏 · 仅播放视频时隐藏 | `HideStatusBar/only-while-playing` | 刷新当前界面 | 当前播放状态可信时立即重算，未知时等下一次播放或暂停。先取消旧的延迟显示。 | [HideStatusBar.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/HideStatusBar.kt) L54 |
| O050 | 自动连播 · 方案 | `KeepAutoplayOn/scheme` | 暂留重启 | 切换方案必涉及宿主 ViewModel。缺少取得与还原现存 LiveData 的可靠路径，先保留重启。 | [KeepAutoPlayOn.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/KeepAutoPlayOn.kt) L338 |
| O051 | 阻止消息撤回 · 保留自己撤回的消息 | `PreventMessageRecall/own` | 下次事件 | 下次撤回判断。关闭保留自己消息时先解析本人判断方法，缺失不能放宽。 | [PreventMessageRecall.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/PreventMessageRecall.kt) L89 |
| O052 | 阻止消息撤回 · 标记被保留的消息 | `PreventMessageRecall/style` | 新数据或重绑 | 已知消息在行重新绑定时应用标记。按需绑定行事件，撤销旧背景，保留本进程已记录 ID。 | [PreventMessageRecall.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/PreventMessageRecall.kt) L89 |
| O053 | 作者主页复制按钮 · 全部信息 | `AddAuthorInfoRow/full` | 新数据或重绑 | 下次作者栏绑定时增删完整信息入口。校验序列化能力，并使旧监听失效。 | [AuthorInfoRow.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/AuthorInfoRow.kt) L182 |
| O054 | 评论区外观 · 透明背景 | `CommentPanelLook/transparent` | 刷新当前界面 | 恢复原背景再应用透明设置，已有图片优先。当前页不可定位时等重置。 | [CommentPanelLook.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CommentPanelLook.kt) L144 |
| O055 | 评论区外观 · 文字颜色 | `CommentPanelLook/text-color` | 刷新当前界面 | 保存前验证颜色，清空时恢复原字色。已绑定列表与输入区须同步更新。 | [CommentPanelLook.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CommentPanelLook.kt) L144 |
| O056 | 评论区外观 · 背景图片 | `CommentPanelLook/background` | 刷新当前界面 | 切换背景图功能时增减分享入口并重绘。独立的选图、移除仍按页面重置重新读文件。 | [CommentPanelLook.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CommentPanelLook.kt) L144 |
| O060 | 评论详情 · 插眼 | `CommentDetails/bookmarks` | 新数据或重绑 | 下次长按及分享面板构建。启用前补查收藏所需目标，关闭只移除入口，不删收藏。 | [CommentDetails.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CommentDetails.kt) L198 |
| O061 | 自动连播 · 显示连播按钮 | `KeepAutoplayOn/button` | 刷新当前界面 | 补挂或撤销已有右栏按钮及回调。未定位时等新右栏，避免隐藏按钮后连播仍卡在关闭。 | [KeepAutoPlayOn.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/KeepAutoPlayOn.kt) L339 |
| O062 | 自动连播 · 按钮样式 | `KeepAutoplayOn/button-style` | 刷新当前界面 | 按新样式重建按钮，先释放旧浮层或内嵌视图。未显示按钮时仅保存。 | [KeepAutoPlayOn.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/KeepAutoPlayOn.kt) L340 |
| O063 | 自动连播 · 记住上次开关状态 | `KeepAutoplayOn/remember` | 下次事件 | 仅显示按钮时有效。保留当前开关，后续手动切换按新策略记忆，下次初始化验证恢复。 | [KeepAutoPlayOn.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/KeepAutoPlayOn.kt) L341 |
| O064 | 自动连播 · 直播间连播时长（秒） | `KeepAutoplayOn/live-seconds` | 下次事件 | 模块方案下从下一次进入直播开始计时。0 不翻页，取消旧任务，不能追补翻页。 | [KeepAutoPlayOn.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/KeepAutoPlayOn.kt) L342 |
| O065 | 自动连播 · 图集连播时长（秒） | `KeepAutoplayOn/images-seconds` | 下次事件 | 模块方案下从下一组图集开始计时。0 不翻页，切走取消计时。 | [KeepAutoPlayOn.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/KeepAutoPlayOn.kt) L343 |
| O067 | 视频底部添加信息 · 添加一行信息 | `VideoBottomInfo/line` | 新数据或重绑 | 重绑底部布局，撤旧行及排队的绘制。开启时优先用新增行，关闭后重新判断宿主标签。 | [VideoBottomInfo.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/VideoBottomInfo.kt) L132 |
| O068 | 视频底部添加信息 · 显示宿主的时间属地标签 | `VideoBottomInfo/host-label` | 新数据或重绑 | 仅未新增信息行时参与计算。下次宿主标签绑定更新，补齐两路可见性判断。 | [VideoBottomInfo.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/VideoBottomInfo.kt) L133 |
| O069 | 视频底部添加信息 · 显示模板 | `VideoBottomInfo/template` | 刷新当前界面 | 已启用新增行且持有当前作品时重绘，否则等下次作品或进度事件。空值用现有模板。 | [VideoBottomInfo.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/VideoBottomInfo.kt) L134 |
| O070 | 视频底部添加信息 · 时间格式 | `VideoBottomInfo/time-pattern` | 刷新当前界面 | 先验证格式，再刷新当前信息行或等下一次进度更新。未启用该行时仅保存。 | [VideoBottomInfo.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/VideoBottomInfo.kt) L135 |
| O086 | 主页作品封面添加信息 · 显示的内容 | `CoverInfo/show` | 新数据或重绑 | 下次封面重绑时重建所选内容，移除不再显示的文字并取消过期绘制任务。 | [CoverInfo.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/CoverInfo.kt) L114 |
| O087 | 主页作品封面添加信息 · 隐藏封面上的点赞数 | `CoverInfo/hide-like-count` | 新数据或重绑 | 下次封面绑定时变更。记录原点赞可见性，切回时按宿主原值恢复。 | [CoverInfo.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/CoverInfo.kt) L115 |
| O088 | 播放净屏 · 保留进度条 | `CleanMode/keep-seek-bar` | 刷新当前界面 | 当前播放页重算进度条的保留规则。撤销上次隐藏结果，和进度时间标签共同验证。 | [CleanMode.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/CleanMode.kt) L93 |
| O089 | 播放净屏 · 同时隐藏弹幕 | `CleanMode/hide-danmaku` | 刷新当前界面 | 校验播放页后重算弹幕显隐。恢复时尊重宿主原本是否显示弹幕。 | [CleanMode.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/CleanMode.kt) L93 |
| O090 | 播放净屏 · 保留标题和作者信息 | `CleanMode/keep-video-info` | 刷新当前界面 | 当前净屏计划重算标题、作者信息，恢复本功能覆盖，不抹掉独立透明度设置。 | [CleanMode.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/CleanMode.kt) L93 |
| O091 | 播放净屏 · 同时隐藏状态栏 | `CleanMode/hide-status-bar` | 刷新当前界面 | 取得或释放本功能的状态栏请求。独立隐藏状态栏功能仍在时不得抢先显示。 | [CleanMode.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/CleanMode.kt) L94 |
| O092 | 播放净屏 · 隐藏后仍可点击 | `CleanMode/keep-clickable` | 刷新当前界面 | 切换透明与移除策略前恢复旧视图属性，核对触摸和可访问性，停用可还原。 | [CleanMode.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/CleanMode.kt) L94 |
| O093 | 自定义控件透明度 · 底部控件（%） | `ControlOpacity/bottom` | 刷新当前界面 | 对当前底部控件重算上限。未单独调文案时同步更新文案，100% 解除覆盖。 | [ControlOpacity.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/ControlOpacity.kt) L71 |
| O094 | 自定义控件透明度 · 单独调节作品文案 | `ControlOpacity/separate-caption` | 刷新当前界面 | 同时重算独立文案值与底部继承关系，不留下两层透明度限制。 | [ControlOpacity.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/ControlOpacity.kt) L72 |
| O095 | 自定义控件透明度 · 作品文案（%） | `ControlOpacity/caption` | 刷新当前界面 | 仅在单独调节开启时覆盖文案。否则保留设置，画面继续跟随底部控件。 | [ControlOpacity.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/ControlOpacity.kt) L73 |
| O096 | 自定义控件透明度 · 顶部控件（%） | `ControlOpacity/top` | 刷新当前界面 | 顶栏低于 100% 才需限制宿主 setter。跨越 100% 时增减监听并恢复宿主最近值。 | [ControlOpacity.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/ControlOpacity.kt) L74 |
| O097 | 自定义控件透明度 · 右侧控件（%） | `ControlOpacity/right` | 刷新当前界面 | 重算右栏及内嵌按钮透明度，保持位置和点击语义。关闭只移除此功能的限制。 | [ControlOpacity.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/ControlOpacity.kt) L75 |
| O098 | 隐藏视频主界面控件 · 隐藏的控件 | `HideVideoControls/hidden` | 刷新当前界面 | 用当前页面重新计算控件集合，增量恢复取消隐藏的 View，清理过期重试。 | [HideVideoControls.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideVideoControls.kt) L118 |
| O099 | 隐藏视频主界面控件 · 隐藏视频底部快速分享按钮 | `HideVideoControls/quick-share` | 新数据或重绑 | 下次快速分享组件绑定或展示时判断。更新相关目标，现有按钮需重新绑定。 | [HideVideoControls.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideVideoControls.kt) L118 |
| O100 | 隐藏视频主界面控件 · 隐藏关注按钮 | `HideVideoControls/follow-button` | 新数据或重绑 | 下次关注按钮绑定。须用局部展示覆盖或恢复原模型，不能持久伪造关注状态。 | [HideVideoControls.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideVideoControls.kt) L118 |
| O101 | 隐藏视频主界面控件（组件） · 要去掉的组件 | `HideFeedComponents/components` | 暂留重启 | 自定义组件名改变构造期集合。已有成员被移除且无逆操作，组件树重建未验证前重启。 | [HideFeedComponents.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideFeedComponents.kt) L150 |
| O102 | 隐藏视频主界面控件（组件） · 隐藏点赞按钮 | `HideFeedComponents/like` | 暂留重启 | 点赞组件在构建时从集合移除。未验证可逆重建前保留重启。 | [HideFeedComponents.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideFeedComponents.kt) L150 |
| O103 | 隐藏视频主界面控件（组件） · 隐藏收藏按钮 | `HideFeedComponents/favorite` | 暂留重启 | 收藏组件依赖组件集合构造。撤销删除需要恢复组件注册及顺序，先保留重启。 | [HideFeedComponents.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideFeedComponents.kt) L150 |
| O104 | 隐藏视频主界面控件（组件） · 隐藏音乐封面（保留「听抖音」） | `HideFeedComponents/music` | 暂留重启 | 音乐封面在组件构建时删除。恢复前保留重启，核对独立听抖音入口仍存在。 | [HideFeedComponents.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideFeedComponents.kt) L150 |
| O105 | 隐藏视频主界面控件（组件） · 隐藏评论按钮 | `HideFeedComponents/comment` | 刷新当前界面 | 评论按钮只需更新可见性。恢复当前右栏并撤销旧监听，不能顺带发布待重启组件列表。 | [HideFeedComponents.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideFeedComponents.kt) L150 |
| O106 | 隐藏视频主界面控件（组件） · 隐藏分享按钮 | `HideFeedComponents/share` | 刷新当前界面 | 分享按钮按当前右栏补挂或恢复。与组件集合规则分批生效，保留原始可见性。 | [HideFeedComponents.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/HideFeedComponents.kt) L150 |
| O107 | 边缘长按倍速 · 上快下慢 | `LongPressSpeed/top-fast` | 下次事件 | 下次完整按下手势取新方向，已按住时固定旧规则到松开或取消。 | [LongPressSpeed.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/playback/LongPressSpeed.kt) L232 |
| O108 | 右侧不喜欢按钮 · 位置 | `AddDislikeButton/position` | 刷新当前界面 | 找到当前右栏时移动按钮，否则等新布局。先移除旧位置与监听，防止重复添加。 | [AddDislikeButton.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/AddDislikeButton.kt) L181 |
| O109 | 右侧不喜欢按钮 · 点击后需要二次确认 | `AddDislikeButton/confirm` | 下次事件 | 下一次点击采用新确认策略。旧弹窗只处理一次，作品切换后旧确认不得执行。 | [AddDislikeButton.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/AddDislikeButton.kt) L182 |
| O110 | 消息下方发送时间 · 时间格式 | `MessageSendTime/pattern` | 新数据或重绑 | 校验格式，已有聊天行重新绑定时刷新文字。缺少适配器上下文时重开聊天页。 | [MessageSendTime.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/MessageSendTime.kt) L60 |
| O111 | 消息下方发送时间 · 文字颜色 | `MessageSendTime/color` | 新数据或重绑 | 已挂载标签也要重设颜色。清空时恢复默认颜色，不能依赖只在创建时运行的代码。 | [MessageSendTime.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/MessageSendTime.kt) L60 |
| O113 | 隐藏评论点赞/踩 · 隐藏点赞 | `HideCommentButtons/like` | 新数据或重绑 | 下次评论行绑定或状态重建隐藏赞。切换时重新检查已有列表，关闭恢复原值，踩按钮独立。 | [HideCommentButtons.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/HideCommentButtons.kt) L136 |
| O114 | 隐藏评论点赞/踩 · 隐藏踩 | `HideCommentButtons/dislike` | 新数据或重绑 | 下次评论行绑定或状态重建隐藏踩。切换时重新检查已有列表，两项都关时撤掉订阅并恢复原状。 | [HideCommentButtons.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/HideCommentButtons.kt) L135 |
| O118 | 长按复制文本 · 长按复制 | `LongPressCopy/targets` | 新数据或重绑 | 评论等下次菜单、文案等下次长按、签名等重绑。按集合增减监听，恢复原长按属性。 | [ViewFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/ViewFeatures.kt) L121 |

<a id="batch-5"></a>

## 第 5 批　后台任务与服务

### 功能（13）

| 编号 | 分类 · 功能 | 功能 ID | 生效时机 | 改造要求和验收边界 | 基线源码 |
|---|---|---|---|---|---|
| F052 | 应用与系统 · 自定义协议发送器 | `CustomProtocolSender` | 安全交接 | 切换发送器可用状态。关闭先禁止新提交，旧请求只收结果，超时不自动重发。 | [CustomProtocolSender.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/CustomProtocolSender.kt) L42 |
| F053 | 应用与系统 · MCP 服务 | `McpServer` | 安全交接 | 启动待监听成功，停用待旧请求和线程退出。端口占用要显示监听失败，不能只看功能已安装。 | [McpServer.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/McpServer.kt) L99 |
| F056 | 使用时长 · 定时关闭 | `TimedClose` | 依条件生效 | 模块计时可撤销倒计时并重排。宿主计时依赖构造，缺少停止句柄时保留重启。 | [TimedClose.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/TimedClose.kt) L58 |
| F066 | 聊天玩法 · 自动续火 | `AutoStreak` | 安全交接 | 撤销旧调度，按账号和当日记录交接。只运行一个计划，不因保存或切换模式重复发消息。 | [AutoStreak.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/streak/AutoStreak.kt) L52 |
| F067 | 聊天玩法 · 自动抢红包 | `OpenRedPackets` | 安全交接 | 下一条新消息采用整套规则。变更时废弃未提交的旧延时任务，已发请求不得重试。 | [OpenRedPackets.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/OpenRedPackets.kt) L68 |
| F084 | 评论 · 检测评论是否发送成功 | `CheckSentComments` | 安全交接 | 下一次评论发送成功时安排检测。关闭撤回未执行检查及分享入口，已发查询只收尾，记录不丢失。 | [CheckSentComments.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CheckSentComments.kt) L178 |
| F088 | 评论 · 评论区发语音替换 | `ReplaceCommentVoice` | 安全交接 | 下次语音评论操作。关闭终止未提交的选文件、转换与延迟重发，已提交不二次派发。 | [ReplaceCommentVoice.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/ReplaceCommentVoice.kt) L55 |
| F096 | 聊天玩法 · 自定义骰子 / 猜拳结果 | `CustomDiceResult` | 安全交接 | 下一次骰子或猜拳操作。关闭取消选择框，已拦截的一次发送只准完成或取消一次。 | [CustomDiceResult.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/CustomDiceResult.kt) L91 |
| F101 | 分享与转发 · 图集与实况无水印下载 | `DownloadOriginalImages` | 安全交接 | 下一项图集或实况保存任务。一次任务固定地址和处理链，停用不改写已保存文件。 | [DownloadOriginals.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/feed/DownloadOriginals.kt) L69 |
| F119 | 消息 · 语音消息转发 | `VoiceForward` | 安全交接 | 下次语音长按菜单。关闭使旧菜单回退并阻止未发出的批量操作，等待已发结果，不重复转发。 | [VoiceForward.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/VoiceForward.kt) L118 |
| F120 | 分享与转发 · 好友分组分享 | `ShareFriendGroups` | 新数据或重绑 | 下次创建分享选择器。撤掉旧分组与头像，派发前复核当前分组版本，禁止向旧名单发送。 | [ShareFriendGroups.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/sharing/ShareFriendGroups.kt) L71 |
| F121 | 聊天玩法 · 小火人自动喂食 | `AutoPetFeed` | 安全交接 | 停止旧轮次后按账号、好友和日志重排。付费条件在实际派发前再校验，未知结果不重试。 | [AutoPetFeed.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/pet/AutoPetFeed.kt) L69 |
| F122 | 聊天玩法 · 自动领取火星 | `AutoSparkClaim` | 安全交接 | 旧任务结束再按账号和当日完成记录重排。保存不清空已领记录，不把重配当成立即领取。 | [AutoSparkClaim.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/claims/AutoSparkClaim.kt) L52 |

### 配置（25）

| 编号 | 所属功能 · 配置 | 功能 ID / 键 | 生效时机 | 改造要求和验收边界 | 基线源码 |
|---|---|---|---|---|---|
| O048 | 定时关闭 · 时间（分钟） | `TimedClose/minutes` | 依条件生效 | 模块方案按保存时刻重排空闲计时并撤旧弹窗。宿主已接管的计时保留重启，核对旧任务是否仍在。 | [TimedClose.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/TimedClose.kt) L140 |
| O049 | 定时关闭 · 方案 | `TimedClose/scheme` | 暂留重启 | 切换方案必涉及宿主倒计时。构造已过且没有可靠停止接口，暂留重启并提示已交付计时状态。 | [TimedClose.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/TimedClose.kt) L140 |
| O057 | 检测评论是否发送成功 · 自动检测 | `CheckSentComments/auto-check` | 安全交接 | 从下一次成功发表评论起调度。关掉后取消未启动的自动检查，保留手动检查。 | [CheckSentComments.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CheckSentComments.kt) L278 |
| O058 | 检测评论是否发送成功 · 检测延迟（秒） | `CheckSentComments/delay-seconds` | 安全交接 | 下一次自动检测取新延迟，旧任务不重复排队。自动检测关闭时仅保存。 | [CheckSentComments.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/comment/CheckSentComments.kt) L278 |
| O073 | 自动续火 · 好友 | `AutoStreak/friends` | 安全交接 | 核对账号和好友集合。交接时停止给移除的好友发消息，保留逐好友当日尝试记录。 | [AutoStreak.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/streak/AutoStreak.kt) L148 |
| O074 | 自动续火 · 消息 | `AutoStreak/mode` | 安全交接 | 整份计划切换。互动表情先检查新增依赖，旧任务结束后才能启动新计划。 | [AutoStreak.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/streak/AutoStreak.kt) L149 |
| O075 | 自动续火 · 文字 | `AutoStreak/text` | 安全交接 | 下一次适用的消息准备阶段使用新文字。沿用计划版本和每日去重，不立即发送。 | [AutoStreak.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/streak/AutoStreak.kt) L150 |
| O076 | 自动续火 · 句子接口地址 | `AutoStreak/hitokoto-url` | 安全交接 | 句子模式按新计划在下一次取句时使用，先验证地址，忽略旧请求迟到的结果。 | [AutoStreak.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/streak/AutoStreak.kt) L151 |
| O077 | 自动续火 · 小时 | `AutoStreak/hour` | 安全交接 | 与分钟合并重算下一执行时刻。保留当日尝试记录，不补发改动前已过的计划。 | [AutoStreak.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/streak/AutoStreak.kt) L152 |
| O078 | 自动续火 · 分钟 | `AutoStreak/minute` | 安全交接 | 与小时一并发布，跨天按原时区规则重新调度，当日已尝试的好友不再发。 | [AutoStreak.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/streak/AutoStreak.kt) L153 |
| O081 | 自动抢红包 · 延迟（毫秒） | `OpenRedPackets/delay-ms` | 安全交接 | 新消息用新延迟，旧排队任务作废。关闭再开也不能让旧任务复活。 | [OpenRedPackets.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/OpenRedPackets.kt) L139 |
| O082 | 自动抢红包 · 领取哪些会话 | `OpenRedPackets/mode` | 安全交接 | 模式和名单一起校验。旧任务取消，新的领取请求只使用新策略，白名单为空时不领取。 | [OpenRedPackets.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/OpenRedPackets.kt) L140 |
| O083 | 自动抢红包 · 黑名单 | `OpenRedPackets/skip-chats` | 安全交接 | 黑名单模式下一条消息起生效。已排队未提交的旧领取作废。 | [OpenRedPackets.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/OpenRedPackets.kt) L141 |
| O084 | 自动抢红包 · 白名单 | `OpenRedPackets/allowed-chats` | 安全交接 | 白名单模式校验允许范围，空名单不能退成全选。提交前再核对当前版本与账号。 | [OpenRedPackets.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/OpenRedPackets.kt) L142 |
| O085 | 自动抢红包 · 口令屏蔽词 | `OpenRedPackets/skip-words` | 安全交接 | 下一条消息起按新词表筛选。变更时取消旧排队任务，不追溯已派发请求。 | [OpenRedPackets.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/OpenRedPackets.kt) L143 |
| O119 | 好友分组分享 · 分组 | `ShareFriendGroups/groups` | 新数据或重绑 | 下次新分享选择器绑定。分组与头像一起校验，旧选择器未派发的分享作废，不能发送到旧名单。 | [ShareFriendGroups.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/sharing/ShareFriendGroups.kt) L185 |
| O120 | 好友分组分享 · 分组头像 | `ShareFriendGroups/avatars` | 新数据或重绑 | 下次分享面板重绑分组头像。移除旧装饰和布局监听，头像与分组版本一致。 | [ShareFriendGroups.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/sharing/ShareFriendGroups.kt) L185 |
| O121 | 小火人自动喂食 · 好友 | `AutoPetFeed/friends` | 安全交接 | 交接前核对账号与好友，移除对象不得再触发未提交喂食。保留周期记录，网络桥未就绪须显示等待。 | [AutoPetFeed.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/pet/AutoPetFeed.kt) L169 |
| O122 | 小火人自动喂食 · 检查间隔（分钟） | `AutoPetFeed/interval-minutes` | 安全交接 | 按新间隔重排下一次检查，撤销旧唤醒，不清空已执行周期，不因切换重复喂食。 | [AutoPetFeed.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/pet/AutoPetFeed.kt) L170 |
| O123 | 小火人自动喂食 · 食物 ID | `AutoPetFeed/food-id` | 安全交接 | 下一轮按新食物策略选择。与允许付费及限额整组验证，提交前重新核对食物。 | [AutoPetFeed.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/pet/AutoPetFeed.kt) L171 |
| O124 | 小火人自动喂食 · 允许付费食物 | `AutoPetFeed/allow-paid` | 安全交接 | 收紧立即拒绝未提交的旧付费操作。放开仅在指定食物和限额都有效后参与新一轮判断。 | [AutoPetFeed.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/pet/AutoPetFeed.kt) L172 |
| O125 | 小火人自动喂食 · 单次价格上限 | `AutoPetFeed/max-price` | 安全交接 | 降额即阻止超额的未提交操作。最终提交前重新核对价格和授权，结果未知不重复提交。 | [AutoPetFeed.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/pet/AutoPetFeed.kt) L173 |
| O126 | 自动领取火星 · 好友 | `AutoSparkClaim/friends` | 安全交接 | 下一轮按已校验的好友集合执行。无效 ID 不得扩大范围，保留账号当日已运行记录。 | [AutoSparkClaim.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/claims/AutoSparkClaim.kt) L131 |
| O127 | 自动领取火星 · 小时 | `AutoSparkClaim/hour` | 安全交接 | 与分钟同步重排。依照每日完成标记判断是否到期，已完成的账号当天不再执行。 | [AutoSparkClaim.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/claims/AutoSparkClaim.kt) L132 |
| O128 | 自动领取火星 · 分钟 | `AutoSparkClaim/minute` | 安全交接 | 与小时一起切换，保留当日去重和未完成的重试边界，跨天按本地时间重算。 | [AutoSparkClaim.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/chat/claims/AutoSparkClaim.kt) L133 |

<a id="batch-6"></a>

## 第 6 批　重启和跨进程一致性

### 功能（10）

| 编号 | 分类 · 功能 | 功能 ID | 生效时机 | 改造要求和验收边界 | 基线源码 |
|---|---|---|---|---|---|
| F018 | 应用与系统 · 跳过小游戏防沉迷校验 | `SkipMinorCheck` | 需新进程 | 主进程与小游戏进程分别读配置。已有进程退出后才一致，重进小游戏可能复用旧进程。 | [SkipMinorCheck.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/miniapp/SkipMinorCheck.kt) L34 |
| F031 | 布局与显示 · 隐藏底部菜单项 | `HideHomeBottomTabs` | 暂留重启 | 底栏列表由宿主构建并缓存。未证实能安全重建前保留重启，始终保留一个标签。 | [HideHomeTabs.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/navigation/HideHomeTabs.kt) L34 |
| F032 | 布局与显示 · 隐藏顶部菜单项 | `HideHomeTopTabs` | 暂留重启 | 顶栏列表单独构建。重建及选中项回退未验证前保留重启，不和底栏共用状态。 | [HideHomeTabs.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/navigation/HideHomeTabs.kt) L34 |
| F036 | 布局与显示 · 自定义全局 DPI | `CustomDpi` | 需重启宿主 | 全局密度会改写 Resources、尺寸及布局。为保证所有页面一致，重启抖音主进程。 | [CustomDpi.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/CustomDpi.kt) L88 |
| F044 | 布局与显示 · 底栏透明 | `TransparentBottomBar` | 暂留重启 | 已拦截的底栏背景和占位高度没有恢复记录。未能双向恢复前保留重启。 | [TransparentBottomBar.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/TransparentBottomBar.kt) L38 |
| F051 | 应用与系统 · 阻止抖音热更新 | `BlockPluginUpdates` | 依条件生效 | 新规则可作用于后续插件加载。对已加载或已错过初始化的插件，须重启才能保证完整结果。 | [BlockPluginUpdates.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/BlockPluginUpdates.kt) L33 |
| F112 | 应用与系统 · 禁用热更新（代码补丁） | `DisableHotUpdates` | 需重启宿主 | 代码补丁在多个进程独立初始化，已执行补丁无法卸载。强行停止抖音再打开，入口前加载的补丁仍可能错过。 | [SimplifyHostFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/SimplifyHostFeatures.kt) L35 |
| F114 | 应用与系统 · 跳过小程序实名弹窗 | `SkipMiniAppRealName` | 需新进程 | 主进程与小程序进程各有一份状态。新进程读取镜像，旧弹窗与存活进程不追改。 | [MiniAppFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/miniapp/MiniAppFeatures.kt) L63 |
| F115 | 广告 · 跳过小程序激励视频 | `SkipMiniAppRewardAds` | 需新进程 | 已有小程序会话有自己的事件状态。等相关进程重建，不能在半途切换处理方式。 | [MiniAppFeatures.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/miniapp/MiniAppFeatures.kt) L166 |
| F116 | 广告 · 移除小程序弹窗广告 | `SkipMiniAppInterstitialAds` | 需新进程 | 新进程下次展示事件使用新值。只退回小程序首页不能证明原进程已退出。 | [SkipInterstitialAds.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/miniapp/SkipInterstitialAds.kt) L25 |

### 配置（4）

| 编号 | 所属功能 · 配置 | 功能 ID / 键 | 生效时机 | 改造要求和验收边界 | 基线源码 |
|---|---|---|---|---|---|
| O001 | 隐藏底部菜单项 · 要隐藏的菜单项 | `HideHomeBottomTabs/hidden` | 暂留重启 | 重启后重建底栏列表，验证已选项被隐藏时仍有可用标签。与顶栏独立。 | [HideHomeTabs.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/navigation/HideHomeTabs.kt) L72 |
| O002 | 隐藏顶部菜单项 · 要隐藏的菜单项 | `HideHomeTopTabs/hidden` | 暂留重启 | 重启后重建顶栏列表。未验证导航状态恢复前不强制刷新首页。 | [HideHomeTabs.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/navigation/HideHomeTabs.kt) L73 |
| O006 | 自定义全局 DPI · DPI | `CustomDpi/dpi` | 需重启宿主 | 0 恢复默认也要重启。提交前校验合法范围，排除非零且低于 170 的值。 | [CustomDpi.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/screen/CustomDpi.kt) L116 |
| O045 | 阻止抖音热更新 · 阻止的插件 | `BlockPluginUpdates/blocked` | 依条件生效 | 新名单在下一次加载时参与判断。已加载插件无法撤销，完整切换需重启。 | [BlockPluginUpdates.kt](../apps/module/src/main/kotlin/io/github/nuke/oss/app/tiktok/feature/general/BlockPluginUpdates.kt) L57 |
