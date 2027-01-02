# PROJECT_MAP — 知序（ZHIXU）项目结构索引

> 本文档是项目的**功能导航与代码定位入口**。路径均相对仓库根目录，全部来自实际文件核对（基线：`v1.5.5` / `versionCode = 11`，2026-12-12）。
> 标注 **【待核实】** 的条目表示职责未被完全确认；标注 **【遗留/未引用】** 表示当前没有活动调用方（仅保留，不代表可随意删除）。

---

## 0. 维护规则（必读）

1. **改代码前先查本文件**：按「功能 → 文件」表直接定位，只在已定位模块内检查与修改。
2. **只有以下情况才扩大搜索**：索引缺失、路径失效、调用关系不明确、需要跨模块修改。
3. **发现索引与代码不一致**：先核实真实实现，再修正文档，不得凭文件名猜测。
4. **每次新增功能 / 移动或重命名文件 / 调整调用关系 / 删除功能时，同步更新对应条目**；删除功能时清理失效路径。
5. 不为建立索引而重构架构；无法确认的职责标注【待核实】，不编造。
6. 提交涉及上述变更时，把 `PROJECT_MAP.md` 一并纳入同一 commit。

---

## 1. 项目总览

| 项 | 内容 |
|---|---|
| 应用 | 知序 ZHIXU（Android，包名 `com.zhixu.app`） |
| 工程结构 | 单模块：`:app`（`settings.gradle.kts`，`rootProject.name = "LiquidGlassApp"`） |
| 语言 / UI | Kotlin + Jetpack Compose；可切换主题：MIUIX（`top.yukonga.miuix.kmp`）与 Glasmio（`io.github.neoruaa.glasmio` 液态玻璃组件，API 31+）+ Kyant Backdrop 液态玻璃与按钮触控反馈 |
| 最低 / 目标 SDK | `minSdk = 24` / `targetSdk = 37`（`app/build.gradle.kts`；Glasmio 仅在 API 31+ 启用，`AndroidManifest.xml` 使用 `tools:overrideLibrary` 保留 API 24 兼容） |
| 版本 | `app/build.gradle.kts` 中 `appVersionName` / `appVersionCode` |
| 本地存储 | Room（`chaoxing_homework.db`，当前 version 12）、SharedPreferences、`filesDir` JSON/图片文件、Keystore 加密文件 |
| 网络 | OkHttp（超星 / Hitokoto / 更新）、`HttpURLConnection`（校园门户）、本地 VPN/代理抓包 |
| 依赖版本表 | `gradle/libs.versions.toml`（Room 2.7.0、OkHttp 4.12.0、Jsoup 1.18.3、miuix 0.9.4、glasmio 0.1.8、backdrop 2.0.2 等） |
| 源码根 | `app/src/main/kotlin/com/zhixu/app/`（下文简写为 `…/app/`） |

### 1.1 顶层目录

| 路径 | 说明 |
|---|---|
| `app/` | 唯一 Android 模块（源码、资源、清单、测试） |
| `app/build.gradle.kts` | 版本号、依赖、`BuildConfig.DEFAULT_PORTAL_HOST` 注入 |
| `app/src/main/AndroidManifest.xml` | 组件注册（见 §9） |
| `app/src/main/res/` | 布局（仅 2 个小组件布局）、drawable、字体、raw 音效、xml 配置 |
| `app/src/test/kotlin/com/zhixu/app/` | 9 个 JVM 单元测试（见 §11） |
| `.github/workflows/main.yml` | GitHub Release 发布后同步到 Gitee Release（含附件） |
| `docs/` | `LIQUID_GLASS_TECH_DESIGN.md`、`RELEASE_GUIDE.md`、`images/*` |
| `CHANGELOG.md` / `README.md` / `GEOMETRIC_UI_RESEARCH.md` | 更新日志 / 项目说明 / 作业页极简几何故障风调研与规范 |
| `build.gradle.kts`、`settings.gradle.kts`、`gradle.properties`、`gradle/` | Gradle 构建配置与 wrapper |
| `local.properties`、`release/`、根目录若干 `.docx/.pdf/.pptx` | 未被 git 跟踪（`git ls-files` 中不存在）；与应用源码无关，**勿改动**；`release/` 内为历史 APK 与旧 `zhixu-update.json` |

### 1.2 分层依赖（自上而下，上层依赖下层）

```
MainActivity / ZhixuApplication
  └─ navigation/LiquidGlassScaffold  （根编排：4 个 Tab + Dock + 全部半屏 Sheet + 阅读器）
       ├─ feature/*  （Screen / Sheet / ViewModel / Widget）
       │     ├─ ui/components、ui/miuix、ui/theme、glass/   （公共 UI）
       │     └─ data/*、domain/auth（Repository / Parser / Store / Service）
       │            └─ HomeworkDatabase（Room，作业 + 课表扩展表共用）
       └─ core/AppState（内存态：主题 / 视图模式 / Dock 光学参数）
```

---

## 2. 应用入口与全局状态

| 功能 | 文件 | 职责 | 关联 |
|---|---|---|---|
| 进程入口 | `…/app/ZhixuApplication.kt` | 异步预载一言字体；有桌面课表组件时恢复刷新触发器并注册前后台生命周期回调 | `HitokotoTypography`、`ScheduleWidgetRefreshCoordinator` |
| 唯一 Activity | `…/app/MainActivity.kt` | Compose 宿主；创建 `ScheduleSyncViewModel` / `HomeworkViewModel` / `HitokotoViewModel` / `UpdateViewModel`；解析深链（`ACTION_OPEN_SCHEDULE_DEEP_LINK`、`ACTION_OPEN_HOMEWORK_DEEP_LINK`、`EXTRA_OPEN_*`）；`DisplayRefreshRatePolicy` 高刷适配；`onResume/onPause` 转发 | `LiquidGlassScaffold`、各 ViewModel、小组件 / 提醒（深链常量） |
| 全局 UI 状态 | `…/app/core/AppState.kt` | `ThemeMode`、`ScheduleViewMode`、Dock 光学参数、`currentDestination`；**仅内存，不持久化**；含 `AmbientStyle`（仅被遗留 `AmbientCanvas` 使用） | `HybridAppTheme`、`SettingsScreen`、`ScheduleScreen` 等 |
| 指数橡皮筋进度 | `…/app/core/ProgressConverter.kt` | **【遗留/未引用】** | 无 |

---

## 3. 导航与页面容器（`navigation/`）

| 功能 | 文件 | 职责 | 关联 |
|---|---|---|---|
| 4 个顶层 Tab 定义 | `navigation/AppDestination.kt` | `Schedule` / `Homework` / `Files` / `Settings` | Dock、Scaffold、MainPageTrack |
| **根编排（修改任何半屏 Sheet 挂载位置先看这里）** | `navigation/LiquidGlassScaffold.kt` | 主题包裹、`MainPageTrack` 承载 4 屏、Dock、更新横幅；挂载全部半屏 Sheet（课程详情 / 背景配置 / 编辑 / 时间配置 / 教学周 / 提醒 / 系统日历 / 一言间隔 / 课表授权 / 作业筛选 / 超星登录 / 更新 / 文件合集详情）与全屏 `DocumentPreviewReaderOverlay`；持有 `CourseBackgroundRepository`、深链与课程↔文件跳转状态 | 几乎所有 feature |
| 页面轨道（120Hz） | `navigation/MainPageTrack.kt` | 4 页常驻；轨道位仅在 layout/graphicsLayer 阶段读取；提供 `LocalIsActivePage` | `PageMotionController` |
| 页面动画控制 | `navigation/PageMotionController.kt` | `trackPosition` 非线性缓动 + 连击速度衔接；`computeSubpixelTrackOffsetsPx` | Scaffold、MainPageTrack |
| 底部 Dock | `navigation/LiquidGlassDock.kt` | 三层液态玻璃 Dock | `glass/DampedDragAnimation`、`InteractiveHighlight` |
| 旧线性页面切换 | `navigation/HorizontalPagerHost.kt`、`navigation/PageTransitionController.kt` | **【遗留/未引用】**（互相引用，无活动调用方） | — |

---

## 4. 课表模块（Schedule）

### 4.1 页面入口与 UI

| 功能 | 文件 | 职责 | 关联 |
|---|---|---|---|
| 课表 Tab 页面 | `feature/schedule/ScheduleScreen.kt` | 顶栏（周徽标、凭据状态、更多菜单）；周视图 / 传统视图切换；彩蛋重抽触发 | `WeeklyCalendarView`、`TraditionalScheduleView`、`ScheduleWidgetSettings` |
| 周视图（网格） | `feature/schedule/view/WeeklyCalendarView.kt` | 5/6/7 列网格、重叠分道、周切换槽位对账动画、当前时间线、彩蛋层、隐藏空周末 | `CourseIdentityMatcher`、`CourseBlockBlurTransitionSurface`、`PlushEasterEggButton` |
| 传统视图（列表） | `feature/schedule/view/TraditionalScheduleView.kt` | 按日卡片列表、周几 Tab（支持隐藏空周末）、自定义背景缩略 | 同上 |
| 授权 / 同步半屏 | `feature/schedule/auth/ScheduleAuthScreen.kt` | 学校源切换（超星课表 / 校园门户）、同步进度、VPN 抓包控制、cookies.json 导入、手动凭据 | `ScheduleSyncViewModel`、`PortalCaptureVpnService` 状态 |
| 课程详情 / 编辑 / 教学周 | `feature/schedule/components/CourseDialogs.kt` | `CourseDetailSheet`、`CourseEditorSheet`、`TeachingWeekPickerSheet` | `CourseBackgroundSheet` 预览、文件缩略图 |
| 时间表配置 | `feature/schedule/components/ScheduleTimeConfigSheet.kt` | 双学校独立节次表编辑、待应用远程时间表、`TimeInputValidator` | `ScheduleSyncViewModel` |
| 上课提醒配置 | `feature/schedule/components/CourseReminderSheet.kt` | 开关、提前量、通知 / 精确闹钟权限 | `CourseReminderScheduler` |
| 系统日历导出 | `feature/schedule/components/SystemCalendarSheet.kt` | 日历权限、导出 / 删除 | `SystemCalendarSyncManager` |
| 课程背景配置 | `feature/schedule/components/CourseBackgroundSheet.kt` | 纯色 / 图片 / GIF、内联裁剪（缩放平移自由旋转）、填充排布与渐进模糊开关、作用域（实例 / 同类 / 科目）、桌面组件独立裁切与遮罩；`buildBackgroundTransitionEvent` | `CourseBackgroundRepository`、`CourseBackgroundImageStore`、`CourseBackgroundEdgeBlurEngine`、`ScheduleWidgetSettings` |
| 背景转场 / 蒙层 | `feature/schedule/components/CourseBackgroundVisualEffects.kt` | 1.2s 三段 20px 模糊渐入渐出、`CourseBlockImageBackdrop`、周切换背景转场 | WeeklyCalendarView、TraditionalScheduleView、GIF 引擎 |
| 彩蛋逻辑 | `feature/schedule/easteregg/ScheduleEasterEgg.kt` | 开关（SP `schedule_easter_egg_prefs_v1`）、1% 概率确定性生成（SplitMix64） | 课表两视图 |
| 彩蛋 UI / 音效 | `feature/schedule/easteregg/ScheduleEasterEggUi.kt` | `PlushEasterEggButton` 挤压回弹、`EasterEggSoundPlayer`（SoundPool + MediaPlayer 兜底）；资源 `res/drawable-nodpi/easter_egg_*.png`、`res/raw/easter_egg_*` | ScheduleScreen、两视图 |

### 4.2 状态与模型

| 功能 | 文件 | 职责 |
|---|---|---|
| 课表领域模型 + 内存状态 | `feature/schedule/model/ScheduleModels.kt` | `CourseItem`、`ScheduleUiState`、`CoursePalette`、`CourseIdentityMatcher`（周切换槽位对账）、`ScheduleSchoolSource` |
| 节次表状态与时间轴布局 | `feature/schedule/model/ScheduleTimeConfigState.kt` | 节次、双学校 `SchoolTimeConfigSnapshot`、`ScheduleTimelineLayout` |
| 课表同步总协调（ViewModel） | `feature/schedule/sync/ScheduleSyncViewModel.kt` | 启动单次同步；门户 / 超星同步；VPN 抓包事件；凭据；时间表优先级；提醒与日历；每次保存后刷新小组件、重排提醒；SP `zx_portal_prefs`(`portal_host`) |

### 4.3 数据层（`data/schedule/`）

| 功能 | 文件 | 职责 |
|---|---|---|
| 同步提供者抽象 + 门户实现 | `data/schedule/ScheduleProvider.kt` | `ScheduleProvider`、`PzhZhixingScheduleProvider` |
| 校园门户 HTTP 客户端 | `data/schedule/ZxPortalApiClient.kt` | `/api/Sch/GetMyEvents` 按月抓取、重试、窗口计算（默认 5 个月） |
| 门户事件解析 | `data/schedule/ZxEventParser.kt` | 解析为 `CourseItem`（含科目分类、跨月去重） |
| 超星课表解析 | `data/schedule/ChaoxingScheduleParser.kt` | `getMyLessons` JSON → `CourseItem`；周次计算（UTC+8）、节次表解析 |
| 超星课表仓库 | `data/schedule/ChaoxingScheduleRepository.kt` | 整学期 / 指定周同步、`ChaoxingScheduleProvider` |
| 门户节次推断 | `data/schedule/PortalTimeConfigMapper.kt` | 由课程时长推断节次表 |
| 本地持久化 | `data/schedule/ScheduleLocalStore.kt` | `filesDir/schedule_local_store.json`（原子写），含各学校节次表、教学周、颜色等 |
| 日期化课程展开 | `data/schedule/ScheduleOccurrenceResolver.kt` | 小组件 / 提醒 / 日历导出共用的唯一展开来源（`instanceKey`、`contentHash`） |
| 科目分类 | `data/schedule/CourseSubjectClassifier.kt` | 优先级：手动指定 > 教务原始字段（顶层/嵌套/`extend` JSON/`extraRawJson`/备注结构化提取，保留真实教务科目不压扁） > 标题/课程号/备注自动归类 > 其他；提供来源枚举 `SubjectCategorySource`、语义色、无断词短徽标与周内科目汇总 |
| 科目筛选与编辑 UI | `feature/schedule/components/ScheduleSubjectFilterBar.kt` | 周视图与传统视图共用顶部「科目筛选条」（周视图高亮目标科目并柔和淡化其余，传统视图实时筛选）；`CourseSubjectEditDialog` 供课程详情页查看来源并修改/自定义/恢复自动科目 |
| 系统日历导出 | `data/schedule/calendar/SystemCalendarSyncManager.kt` | 幂等导出，仅按记录的 `Events._ID` 删除；Room 表 `calendar_exported_events` |
| 提醒调度 | `data/schedule/reminder/CourseReminderScheduler.kt` | AlarmManager 事件驱动，14 天窗口、最多 64 个闹钟；每日 00:05 滚动 |
| 提醒触发 | `data/schedule/reminder/CourseReminderReceiver.kt` | `ACTION_TRIGGER` / `ACTION_DAILY_ROLLOVER`；去重；通知渠道 `zhixu_course_reminder` |
| 系统事件恢复 | `data/schedule/reminder/ScheduleSystemEventReceiver.kt` | 开机 / 时间 / 时区 / 日期 / 升级后恢复课表闹钟、作业/考试截止闹钟、WorkManager 周期任务并刷新小组件 |

### 4.6 后台定时凭证维护、课程同步与过期/VPN 通知（`data/schedule/maintenance/`）

| 功能 | 文件 | 职责 |
|---|---|---|
| 模型与纯策略 | `ScheduleMaintenanceModels.kt` | 5 态 `CredentialHealthState`（有效 / 即将过期 / 已过期 / 验证失败 / 未知）、`SyncOutcomeCategory`、`ScheduleMaintenanceConfig`（默认 3 小时，1–24h 可配）、`ScheduleMaintenancePolicy`（HTTP 401/403 vs 5xx/网络分类、课程 SHA-256 指纹去重、通知冷却去重、触发合并、有界重试） |
| 持久化状态仓库 | `ScheduleMaintenanceStore.kt` | SP `schedule_maintenance_prefs_v1` + `StateFlow<ScheduleMaintenanceSnapshot>`（仅存脱敏状态、时间戳、指纹与配置，绝不落盘明文 Cookie/Token） |
| 共享维护引擎 | `ScheduleMaintenanceEngine.kt` | 全局 `Mutex` 互斥，复用 `CredentialStore` / `ChaoxingCookieVault` / `ZxPortalApiClient`（支持响应头合法续期）/ `ChaoxingScheduleRepository` / `ScheduleLocalStore`；无变化跳过落盘与 UI 刷新；确认过期后暂停周期任务并触发前台弹窗或后台通知；提供 `verifyAndCommitVpnCapture` 在 VPN 完整捕获后离线程校验并按前后台分流通知 |
| WorkManager 周期任务 | `ScheduleMaintenanceWorker.kt`、`ScheduleMaintenanceScheduler.kt` | 唯一周期任务 `zhixu_schedule_periodic_maintenance`（默认 3 小时、`NetworkType.CONNECTED` + `requiresBatteryNotLow`、`ExistingPeriodicWorkPolicy.UPDATE`、指数退避最多 2 次重试） |
| 本地通知入口 | `ScheduleAuthNotificationHelper.kt` | 渠道 `zhixu_credential_expiry`（高优先级凭证过期提醒，点击深链 `DESTINATION_SCHEDULE_AUTH` 直达凭证获取页）与 `zhixu_vpn_capture_success`（VPN 校验成功单次通知，点击深链 `DESTINATION_VPN_CAPTURE_SUCCESS` 直返课表主页）；兼容 Android 13+ `POST_NOTIFICATIONS` |
| 前后台追踪与设置页 | `ZhixuApplication.kt`（`AppForegroundTracker`）、`MainActivity.kt`（深链路由）、`LiquidGlassScaffold.kt`（前台过期强提醒弹窗 + VPN 轻提示）、`SettingsScreen.kt`（后台同步开关、间隔选择、凭证状态徽章、最近/下次同步时间与立即同步） | 端到端闭环 |

### 4.4 课程背景自定义（`data/schedule/background/`）

| 功能 | 文件 | 职责 |
|---|---|---|
| 模型与身份解析 | `CourseBackgroundModels.kt` | 作用域（`INSTANCE > GROUP > SUBJECT`）、模式、裁剪参数、`CourseBackgroundIdentity`、`CourseBackgroundMath`（对比度 / HSV / 旋转裁剪几何） |
| 仓库（Room） | `CourseBackgroundRepository.kt` | 表 `course_block_backgrounds`、`course_subject_categories`；保存 / 恢复默认 / 清理孤立文件；改动后主动刷新桌面组件 |
| 图片存储与缓存 | `CourseBackgroundImageStore.kt` | `filesDir/course_backgrounds/`；有界解码；LRU（24MB 主图 / 8MB 组件槽）；`renderWidgetSlotBitmap` |
| 填充与模糊引擎 | `CourseBackgroundEdgeBlurEngine.kt` | 超范围 `REPEAT` / `MIRROR` 平铺、渐进模糊、桌面组件左→右模糊遮罩、已结束暗化灰度、裁剪临时大图（≥1.5×1.5，受内存上限约束） |
| GIF 引擎 | `CourseBackgroundGifEngine.kt` | GIF 校验 / 共享缓存 / 持久化 / Compose 播放；`GifPlaybackCoordinator` 并发限流 |
| GIF 解码 | `GifFrameDecoder.kt` | 纯 Kotlin GIF87a/89a 解码（仅被 GIF 引擎调用） |

**注意**：`HomeworkDatabase` 同时承载课表扩展表（提醒、小组件状态、日历导出、背景、科目分类），改表结构需写迁移并同步更新 §8。

### 4.5 桌面课表小组件（`feature/schedule/widget/`）

| 功能 | 文件 | 职责 |
|---|---|---|
| 小组件 Provider | `ScheduleWidgetProvider.kt` | 2×3 课表组件；动作 `ACTION_PREV_DAY/NEXT_DAY/SELECT_DAY/PREV_WEEK/NEXT_WEEK/TOGGLE_WEEK/REFRESH/TIMELINE_TICK`；4 种课程视觉状态；自定义背景 / 已结束暗化；隐藏空周末；渲染指纹去重 |
| 统一刷新协调器 | `ScheduleWidgetRefreshCoordinator.kt` | 课表 + 作业组件共用：动态 `TIME_TICK` 等广播接收、单一 AlarmManager 边界闹钟、JobScheduler 周期 / 边界作业、去抖合并 |
| 后台作业 | `WidgetRefreshJobService.kt` | `JobService`，委托协调器刷新 |
| 设置 | `ScheduleWidgetSettings.kt` | SP `schedule_widget_settings_v1`：`text_scrim_mode`、`progressive_blur_width`、`hide_empty_weekend`（`hideEmptyWeekendState` 供主界面联动） |
| 资源 | `res/layout/widget_schedule_2x3.xml`、`res/xml/schedule_widget_info.xml`、`res/drawable/widget_*.xml`、`res/anim/widget_slide_fade_*.xml`、`res/values*/colors.xml` | 布局与样式 |

---

## 5. 作业与文件模块（Homework / Files）

### 5.1 UI 与 ViewModel

| 功能 | 文件 | 职责 |
|---|---|---|
| 作业 Tab | `feature/homework/HomeworkScreen.kt` | 作业 / 考试切换、MIUIX 下拉刷新（`PullToRefresh`）、默认/几何双卡片风格非线性切换、按科目分组、深链定位、同步错误横幅、附件对话 |
| 作业卡片与筛选 | `feature/homework/HomeworkComponents.kt` | `HomeworkTaskCard`（默认风格，已移除正面学习通跳转按钮）、共用 `HomeworkExpandedDetailPanel`（保留详情页学习通跳转）、`HomeworkFilterHalfSheet`、`attachmentIconFor` |
| **作业极简几何风格与状态动画模块（`feature/homework/geometric/`）** | `HomeworkCardStyle.kt`（风格枚举与 SP `homework_card_style_prefs_v1` 持久化）、`GeometricStatusIcon.kt`（Material Symbols Sharp Apache-2.0 实心矢量路径与圆形已完成图标、40% 透明局部裁切背景与 `✔` 笔画路径）、`HomeworkStatusTransition.kt`（四阶段状态更新动画：左→右反色覆盖[深白/浅黑] → 居中完整大 `✔` 笔画绘制与绘制中 4×35ms 仅对勾闪烁 → 复用 `SharedBlurEffectPool` 原有 20px 高斯模糊渐出，总计 1300ms）、`HomeworkAnimationQueue.kt`（状态变化队列：自上而下 100ms 间隔、筛选锚定与取消）、`GeometricHomeworkCard.kt`（直角矩形 + 固定 15px 左侧黄色边条 + 40% 裁切矢量背景图标 + 展开详情）、`HomeworkRefreshController.kt`（下拉刷新单飞合并、加载态与动画触发） | 依赖 `CourseBackgroundVisualEffects.SharedBlurEffectPool` / `HomeworkExpandedDetailPanel` / `HitokotoTypography` |
| 主题与格式化 | `feature/homework/HomeworkTheme.kt` | 配色、紧急度、倒计时格式 |
| **作业 / 文件共用 ViewModel** | `feature/homework/HomeworkViewModel.kt` | 同步、下拉刷新（委托 `HomeworkRefreshController`）、状态变更队列（`HomeworkAnimationQueue`）、登录登出、详情按需加载、预览图保存、文件与合集增删、演示数据；仅数据实际变化时通知小组件 |
| 图片加载 | `feature/homework/ChaoxingImageLoader.kt` | 带 Cookie 的远程图 / 本地 / SAF 图加载（LRU 48） |
| 超星登录半屏 | `feature/homework/ChaoxingLoginSheet.kt` | WebView 登录 + 手动 Cookie |
| 超星 WebView 页 | `feature/homework/ChaoxingWebActivity.kt` | 作业 / 附件在线预览、JS 桥、保存预览图（Manifest 已注册） |
| 作业桌面组件 | `feature/homework/widget/HomeworkWidgetProvider.kt` | 未完成作业列表；逾期保留窗口 SP `homework_widget_settings_v1`；动作 `…homework_widget.ACTION_REFRESH` |
| **作业/考试截止提醒配置半屏** | `feature/homework/reminder/DeadlineReminderSheet.kt` | MIUIX 半屏配置：总开关、作业截止与考试结束独立开关及预设/自定义提前时长（5–10080 分钟）、Android 13+ 通知权限引导与 Android 12+ 精确闹钟降级提示 |
| 文件 Tab | `feature/files/FilesScreen.kt` | 合集 + 独立 / SAF 文件、搜索排序筛选、关联编辑、删除确认 |
| 合集详情半屏 | `feature/files/HomeworkCollectionDetailSheet.kt` | 附件 / 页缩略、三级删除确认 |
| 连续阅读器 | `feature/files/DocumentPreviewReaderOverlay.kt` | 全屏纵向阅读、缩放、页码、状态记忆 |

### 5.2 数据层（`data/homework/`）

| 功能 | 文件 | 职责 |
|---|---|---|
| Room 数据库（共用） | `HomeworkDatabase.kt` | `chaoxing_homework.db` **version 12**，16 个实体、3 个 DAO（`HomeworkDao`、`CourseBackgroundDao`、`CourseSubjectDao`），迁移 `MIGRATION_1_2` … `MIGRATION_11_12` |
| 领域模型 | `HomeworkModels.kt` | `TaskType`/`TaskStatus`/`Subject` 等与数据类 |
| 同步引擎 | `HomeworkSyncEngine.kt` | `Semaphore` 有界并发按课程拉取作业/考试与预算化详情补全、增量对比写库（无变化跳过写入与 UI 刷新）、精确返回 `HomeworkStatusChange` 状态变更清单与耗时；`TaskBuckets` |
| 网络源 | `ChaoxingSource.kt` | 课程、`workList`、`examList`、详情、打开链接重新解析 |
| HTTP 封装 | `ChaoxingHttp.kt` | OkHttp（透明 Gzip 压缩、keep-alive 连接池 `ConnectionPool(8, 5m)` 与单主机并发调度器）；Cookie 仅发往 `chaoxing.com` |
| 列表 / 参数解析 | `ChaoxingParsers.kt` | 端点常量、列表解析、答题 URL 参数 |
| 详情解析 | `ChaoxingDetailParser.kt` | 题目 / 选项 / 附件抽取、文本清洗 |
| Cookie 保险库 | `ChaoxingCookieVault.kt` | Keystore 加密（SP `chaoxing_cookie_vault_v1`）、WebView 注入 / 收割 |
| 附件解析 | `ChaoxingAttachmentResolver.kt` | 预览页 → 真实下载地址 |
| 预览图保存 | `ChaoxingPreviewImageSaver.kt` | 多级捕获，保存至 `filesDir/homework_preview_images/`，写合集相关表 |
| 附件下载 + 打开 | `HomeworkAttachmentDownloader.kt` | `HomeworkAttachmentDownloader`（**当前未被 ViewModel / WebActivity 实例化**，仅测试覆盖）；`LocalFileOpener` 被活动代码使用 |
| 作业科目分类 | `SubjectClassifier.kt` | 课程名 → 14 类 `Subject` |
| **作业/考试截止提醒后台调度（`data/homework/reminder/`）** | `DeadlineReminderModels.kt`（配置模型、纯规划器 `DeadlineReminderPolicy`、`taskKey\|dueAt\|leadMinutes` 指纹去重与临近截止边界判定）、`DeadlineReminderStore.kt`（SP `deadline_reminder_prefs_v1` 持久化配置/排程表/原子去重记录）、`DeadlineReminderNotifier.kt`（独立渠道 `zhixu_deadline_reminder`、防覆盖唯一通知 ID、深链直达作业/考试详情）、`DeadlineReminderScheduler.kt`（`Mutex` 互斥、`AlarmManager` 按需精确/非精确降级调度、数据同步/变更/重启自动重排）、`DeadlineReminderReceiver.kt`（`goAsync()` 异步查库复核与去重触发） | 复用 `HomeworkDatabase`（`tasks` 表的 `WORK` 与 `EXAM`）、`MainActivity` 作业深链、`ScheduleSystemEventReceiver`、`ScheduleMaintenanceWorker` |

---

## 6. 一言（Hitokoto）

| 功能 | 文件 | 职责 |
|---|---|---|
| 网络 + 缓存 | `data/hitokoto/HitokotoRepository.kt` | `GET https://v1.hitokoto.cn/?encode=json`，预取、历史去重、内置兜底语句 |
| 设置与模型 | `data/hitokoto/HitokotoSettings.kt` | SP `hitokoto_settings_v1`，含间隔（秒）与旧版分钟迁移 |
| 状态机 / ViewModel | `feature/hitokoto/HitokotoViewModel.kt` | 两阶段切换、前后台感知自动刷新；`LocalHitokotoAmbient`、`LocalIsActivePage` |
| 渲染 | `feature/hitokoto/HitokotoBanner.kt` | 紧凑 / 展开渲染，水面沉浮、击散重组、逐字漂浮 |
| 动效数学 | `feature/hitokoto/HitokotoMotionMath.kt` | 纯函数：漂浮、击散、布局占位 |
| 断行 | `feature/hitokoto/HitokotoTextSegmenter.kt` | 标点 / 避头尾断行与分页 |
| 字体 | `feature/hitokoto/HitokotoTypography.kt` | 异步加载 `res/font/noto_serif_sc_semibold.otf`；被作业卡片与文件页复用 |
| 刷新间隔半屏 | `feature/hitokoto/HitokotoAutoRefreshSheet.kt` | 5–10800 秒输入与预设 |

---

## 7. 设置与更新

| 功能 | 文件 | 职责 |
|---|---|---|
| 设置页 | `feature/settings/SettingsScreen.kt` | 外观 / 视图 / 作业卡片风格（默认/几何） / 彩蛋 / 学校源 / 教学周 / 同步月数 / 后台同步 / 课前提醒 / 作业与考试截止提醒 / 日历 / 小组件设置 / 一言 / Dock 光学 / 更新通道与检查 |
| 更新 ViewModel | `feature/update/UpdateViewModel.kt` | 双渠道仓库、24h 自动检查、检测到新版本触发居中强提醒弹窗（单会话按版本去重）、下载→校验→安装、回前台恢复 |
| 更新 UI | `feature/update/UpdateDialog.kt` | `UpdateStrongPromptDialog`（MIUIX 居中弹窗强提醒，展示版本/大小/更新日志并支持一键立即更新）、`UpdateDialog`（更新详情与下载进度半屏）与浮动横幅 |
| 渠道与持久化 | `data/update/UpdateChannel.kt` | `GITEE`（默认，`Okia114/ZHIXU`）/ `GITHUB`（`roninVW/ZHIXU`）；SP `zhixu_update_channel_prefs_v1` |
| 元数据与状态机 | `data/update/UpdateMetadata.kt` | `zhixu-update.json` 严格解析（schema 1）、`UpdateUiState` |
| 渠道服务 | `data/update/GiteeReleaseService.kt`、`data/update/GitHubReleaseService.kt` | 各自 Release API、ETag、强制 HTTPS |
| 评估 | `data/update/UpdateChecker.kt` | 纯函数：仅按 `versionCode` 比较，禁止降级 |
| 仓库 / 缓存 | `data/update/UpdateRepository.kt` | 单渠道、独立缓存 SP、24h 节流 |
| 下载 | `data/update/ApkDownloader.kt` | 流式下载到 `cacheDir/apk_updates/`，HTTPS 校验 |
| 校验 | `data/update/ApkVerifier.kt` | 大小 / SHA-256 / 包名 / 版本码，失败即删除 |
| 安装 | `data/update/ApkInstaller.kt` | `FileProvider` + 系统安装器，未知来源授权引导 |

**发布链路**：`.github/workflows/main.yml`（GitHub Release → Gitee Release + 附件）；发布步骤见 `docs/RELEASE_GUIDE.md`；版本号在 `app/build.gradle.kts` 并同步 `CHANGELOG.md`。

---

## 8. 认证、抓包与网络

| 功能 | 文件 | 职责 |
|---|---|---|
| Keystore 加解密 | `data/auth/KeystoreCrypto.kt` | AES-256-GCM（被 `CredentialStore`、`ChaoxingCookieVault` 使用） |
| 门户凭据存储 | `data/auth/CredentialStore.kt` | `filesDir/zx_portal_cred.enc` |
| 凭据模型 | `data/auth/PortalCredentials.kt` | 脱敏 `toString`、JSON 三种导入格式、主机校验 |
| 抓包累积器 | `data/auth/PacketCaptureManager.kt` | 仅保留必要 Cookie + Bearer，快照脱敏 |
| 前台 VPN 抓包服务 | `data/vpn/PortalCaptureVpnService.kt` | 一键抓取，3 分钟空闲回收；`VpnCaptureBridge` |
| 明文 HTTP 过滤 | `data/vpn/TargetTrafficFilter.kt` | 仅头部检查，显式主机 / 自动发现 |
| TUN 转发 | `data/vpn/TunPacketForwarder.kt` | IPv4/IPv6 TCP/UDP 用户态转发 |
| 本地代理 | `domain/auth/LocalCaptureProxy.kt` | 环回 HTTP 代理（默认 8899，HTTPS 盲隧道） |
| 临时代理管理 | `data/network/TemporaryProxyManager.kt` | **部分遗留**：`ScheduleSyncViewModel` 仍实例化，但无 UI 触发 `startAutoCapture`，抓取以 VPN 为主 |
| 状态枚举 | `domain/auth/AuthStatus.kt` | `AuthStatus`、`AuthErrorCategory` |
| JWT 检查 | `domain/auth/JwtInspector.kt` | 纯 Kotlin 解析过期时间 |

---

## 9. Android 清单组件（`AndroidManifest.xml`）

| 组件 | 类 | 说明 |
|---|---|---|
| Application | `.ZhixuApplication` | §2 |
| Activity | `.MainActivity`（LAUNCHER，`singleTop`）、`.feature.homework.ChaoxingWebActivity` | |
| Service | `.data.vpn.PortalCaptureVpnService`（前台，`specialUse`）、`.feature.schedule.widget.WidgetRefreshJobService`（JobService） | |
| Receiver | `ScheduleWidgetProvider`、`HomeworkWidgetProvider`、`CourseReminderReceiver`（不导出）、`DeadlineReminderReceiver`（不导出）、`ScheduleSystemEventReceiver`（BOOT / TIME_SET / TIMEZONE / DATE / PACKAGE_REPLACED） | |
| Provider | `androidx.core.content.FileProvider`，路径见 `res/xml/file_paths.xml`（`homework_attachments/`、`apk_updates/`） | |
| 网络安全 | `res/xml/network_security_config.xml`（允许明文，用于用户配置的校园门户与环回） | |
| 权限 | INTERNET、ACCESS_NETWORK_STATE、FOREGROUND_SERVICE(+SPECIAL_USE)、POST_NOTIFICATIONS、REQUEST_INSTALL_PACKAGES、RECEIVE_BOOT_COMPLETED、SCHEDULE_EXACT_ALARM、READ/WRITE_CALENDAR | |

---

## 10. 公共 UI、主题与资源

| 类别 | 文件 | 状态 |
|---|---|---|
| 页面脚手架（4 个 Tab 共用） | `ui/components/ProgressiveTopBar.kt`（`ProgressivePageScaffold`） | 活动 |
| 折叠标题 | `ui/components/CollapsingPageTitle.kt` | 活动 |
| 背景模糊（渐进 / 均匀磨砂） | `ui/components/ProgressiveBackdropBlur.kt` | 活动 |
| 统一半屏容器（11 处使用） | `ui/components/MiuixHalfSheet.kt`（内置嵌套 `LiquidSubmenuHost`；液态玻璃主题下自动切换为 `GlasmioSheetSurface` 实时采样玻璃面板） | 活动 |
| **可切换液态玻璃主题与自适应组件桥接（`ui/adaptive/`）** | `AppUiThemeStyle.kt`（`MIUIX` / `LIQUID_GLASS` 枚举、SP `app_ui_theme_style_prefs_v1` 持久化、`AppUiThemeStore` API 31+ 安全回退与 `LocalUiThemeStyle`）、`LiquidButtonTouchFeedback.kt`（仿 `Kyant0/AndroidLiquidGlass` 的弹簧果冻缩放、橡胶阻力拖拽形变与触摸点径向高光 `AGSL RuntimeShader`，被动指针监听不抢点击与滚动）、`ZhixuAdaptiveComponents.kt`（全项目 MIUIX ↔ Glasmio 0.1.8 无缝映射：`Button`/`TextButton`/`IconButton`/`Card`/`SmallTitle`/`HorizontalDivider`/`InfiniteProgressIndicator`/`Slider`/`TabRowWithContour`/`TextField`/`SwitchPreference`/`ArrowPreference`/`SliderPreference`/`OverlayDialog`/`AdaptiveSearchBar`/`AdaptivePullToRefresh`，所有 Glasmio 按钮均附加液态触控反馈） | 活动（覆盖全应用与 `ChaoxingWebActivity`） |
| **独立毛玻璃子菜单模块（`LiquidSubmenu`）** | `ui/submenu/LiquidSubmenu.kt`（公开 API：`LiquidSubmenuHost`、`LiquidIconSubmenu`、`LiquidSubmenu`、`LiquidDropdownPreference`；液态玻璃主题下自动使用 `GlasmioListRow` 与 `GlasmioIconButton`）、`LiquidSubmenuModel.kt`（数据模型与主题色微透明毛玻璃 Token）、`LiquidSubmenuMotion.kt`（双弹簧 Folme 物理、Transform / DropdownArc 轨迹、安全区边缘避让与上下翻转）、`LiquidSubmenuState.kt`（锚点坐标追踪、关闭速度回弹、宿主状态机）、`LiquidSubmenuRenderer.kt`（复用 `kyant0:backdrop` 的主题色微透明磨砂表面与降级方案、前景菜单行） | 活动（全面替代全项目 12 处原 MIUIX 子菜单） |
| 混合主题桥接 | `ui/miuix/MiuixAppTheme.kt`（`HybridAppTheme`：同时桥接 `MiuixTheme`、`GlasmioTheme` 与 `LiquidGlassTheme`；`LiquidGlassScaffold.kt` 在液态玻璃模式下自动挂载 `GlasmioBackdropHost` 与页级 `LocalBlurBackdrop`） | 活动 |
| 标签 / 统计卡片 | `ui/miuix/MiuixComponents.kt` | `MiuixTagBadge` 活动；`MiuixStatCard` **【未引用】** |
| 液态玻璃主题 | `ui/theme/Color.kt`、`GlassTokens.kt`、`Theme.kt` | 活动（主要用于 Dock） |
| Dock 物理 / 手势 | `glass/DampedDragAnimation.kt`、`DragGestureInspector.kt`、`InteractiveHighlight.kt` | 活动（Dock 使用） |
| 遗留液态组件 | `glass/LiquidButton.kt`、`LiquidGlassSurface.kt`、`LiquidMorphMenu.kt`、`LiquidSlider.kt`、`LiquidToggle.kt` | **【遗留/未引用】** |
| 遗留 UI | `ui/components/AmbientCanvas.kt`、`AnimatedPageTitle.kt`、`GlassCards.kt`、`TopBlurLayer.kt`、`TopProgressiveBlur.kt` | **【遗留/未引用】** |
| 资源 | `res/font/noto_serif_sc_semibold.otf`；`res/raw/easter_egg_naiwa.wav`、`easter_egg_taffy.m4a`；`res/drawable-nodpi/easter_egg_*.png`、`ic_launcher_foreground.png`；`res/mipmap-*`；`res/layout/widget_homework.xml`；`res/xml/homework_widget_info.xml` | |

---

## 11. 测试（`app/src/test/kotlin/com/zhixu/app/`）

| 文件 | 覆盖范围 |
|---|---|
| `AuthAndSyncUnitTest.kt` | 凭据解析 / 脱敏、JWT、门户 API 客户端、事件解析、课表状态合并、代理抓包 |
| `ChaoxingHomeworkUnitTest.kt` | 作业解析 / 同步引擎 / 附件解析下载 / Cookie 保险库 / 预览图保存 / 打开链接 |
| `ChaoxingScheduleUnitTest.kt` | 超星课表解析、周次计算、整学期同步 |
| `CourseBackgroundUnitTest.kt` | 背景身份与优先级、颜色与几何、平铺 / 渐进模糊、转场数学、GIF、临时裁剪内存上限、小组件相关、高刷策略、已结束暗化 |
| `CourseSubjectRedesignUnitTest.kt` | 教务多形态科目字段提取（顶层/嵌套/字符串 `extend`/备注/`extraRawJson`）、保留教务原始科目、手动/教务/自动优先级、无断词短徽标与汇总排序 |
| `DeadlineReminderUnitTest.kt` | 作业/考试截止提醒总开关与分类开关、已完成/已过期/演示任务过滤、临近截止立即触发与指纹去重、截止延期/提前时长修改重排、触发期二次复核及并发任务独立通知 ID |
| `DualSchoolTimeConfigUnitTest.kt` | 节次推断、双学校独立配置、时间输入校验 |
| `GeometricHomeworkUnitTest.kt` | 作业卡片风格、15px 左黄条、40% 透明 Material Symbols Sharp 矢量路径解析、1300ms 四阶段反色覆盖与 4×35ms 绘制中仅对勾闪烁、100ms 自上而下队列与取消、刷新单飞合并、并发同步提速与无变化跳写 |
| `GitHubUpdateUnitTest.kt` | 更新评估、GitHub / Gitee 渠道、下载与校验 |
| `HitokotoAndHalfSheetUnitTest.kt` | 一言解析 / 断行 / 动效状态机、半屏阈值 |
| `ScheduleExtensionsUnitTest.kt` | 展开器、提醒调度、日历导出、小组件边界与刷新、作业小组件、彩蛋 |
| `ScheduleMaintenanceUnitTest.kt` | HTTP 状态分类、5 态凭证健康评估、响应头合法续期合并、课程指纹变化检测、过期通知冷却去重、触发合并、WorkManager 有界重试策略 |
| `ui/adaptive/AdaptiveLiquidGlassThemeUnitTest.kt` | 界面风格持久化解析、API 31+ 液态玻璃安全回退、Kyant0 风格按压缩放与拖拽橡胶形变物理 |
| `ui/submenu/LiquidSubmenuUnitTest.kt` | 子菜单 Folme 双弹簧非对称物理、安全区避让与自动翻转、Transform / DropdownArc 几何帧、宿主中途反向与切换状态机 |
| `UiTransitionUnitTest.kt` | 顶栏模糊分层、页面轨道偏移、折叠标题、周切换对账、VPN 过滤 / 包校验 |

运行：`./gradlew :app:testDebugUnitTest`（Windows 用 `.\gradlew.bat`）。

---

## 12. 持久化位置速查

| 数据 | 位置 |
|---|---|
| 课表 / 节次 / 教学周 | `filesDir/schedule_local_store.json` |
| 作业、文件、合集、提醒、小组件状态、日历导出、课程背景、科目分类 | Room `chaoxing_homework.db`（version 12） |
| 门户凭据（加密） | `filesDir/zx_portal_cred.enc` |
| 超星 Cookie（加密） | SP `chaoxing_cookie_vault_v1` |
| 课程背景图 / GIF | `filesDir/course_backgrounds/` |
| 作业预览图 | `filesDir/homework_preview_images/` |
| 作业附件 | `filesDir/homework_attachments/` |
| APK 下载缓存 | `cacheDir/apk_updates/` |
| 门户主机 | SP `zx_portal_prefs` (`portal_host`) |
| 一言设置 / 缓存语句 | SP `hitokoto_settings_v1` |
| 彩蛋开关 | SP `schedule_easter_egg_prefs_v1` |
| 课表小组件设置 | SP `schedule_widget_settings_v1` |
| 界面风格（MIUIX / 液态玻璃） | SP `app_ui_theme_style_prefs_v1`（`ui_theme_style`） |
| 作业卡片风格（默认 / 几何） | SP `homework_card_style_prefs_v1` |
| 作业/考试截止提醒配置与去重记录 | SP `deadline_reminder_prefs_v1`（仅非敏感配置、排程表与已发指纹） |
| 作业小组件设置 | SP `homework_widget_settings_v1` |
| 后台定时同步与凭证状态 | SP `schedule_maintenance_prefs_v1`（仅脱敏状态与配置，不含明文凭证） |
| 更新渠道 / 缓存 | SP `zhixu_update_channel_prefs_v1`、`zhixu_github_update_cache_v1`、`zhixu_gitee_update_cache_v1` |
| 主题 / 视图模式 / Dock 光学 | 仅内存（`AppState`），重启恢复默认 |

---

## 13. 修改注意事项（跨模块耦合）

| 场景 | 必须同步检查 |
|---|---|
| 改 `CourseItem` 字段 | `ScheduleModels.kt` → `ScheduleLocalStore.kt`（序列化）→ 两个解析器（`ZxEventParser`、`ChaoxingScheduleParser`）→ `ScheduleOccurrenceResolver` → 测试 |
| 改 Room 实体 / 表 | `HomeworkDatabase.kt`（升 version + 新增迁移）→ 对应 Repository / DAO 使用方 → 更新本文 §5.2、§12 |
| 改课程背景数据结构 / 优先级 | `CourseBackgroundModels.kt` → `CourseBackgroundRepository.kt` → `CourseBackgroundSheet.kt` → 两课表视图 → `ScheduleWidgetProvider.kt`（`resolveForWidget`）→ 转场构建函数 |
| 改小组件展示 / 刷新 | `ScheduleWidgetProvider.kt` / `HomeworkWidgetProvider.kt` 与 `ScheduleWidgetRefreshCoordinator.kt`（两组件共用同一套刷新与闹钟）→ 布局 `res/layout/widget_*.xml` |
| 改半屏 Sheet 的挂载 / 入口 | `LiquidGlassScaffold.kt`（统一挂载点）+ 对应 Screen |
| 新增 UI 控件 / 页面 | 交互组件优先从 `com.zhixu.app.ui.adaptive.*` 导入，避免直接引用 `top.yukonga.miuix.kmp.*` 控件导致切换液态玻璃主题时漏切；新增按钮类 Glasmio 组件需挂载 `Modifier.liquidGlassButtonFeedback(...)` |
| 新增 / 改子菜单入口 | 统一使用 `ui/submenu/`（顶栏/动作菜单用 `LiquidIconSubmenu` / `LiquidSubmenu`，设置行选择器用 `LiquidDropdownPreference`）；根宿主在 `LiquidGlassScaffold.kt`（复用 `rootBackdrop`），半屏宿主在 `MiuixHalfSheet.kt`（按需记录 `sheetBackdrop`）。已替换原 MIUIX 子菜单共 12 处：`ScheduleScreen.kt`(1)、`FilesScreen.kt`(1)、`ScheduleAuthScreen.kt`(1)、`CourseDialogs.kt`(1)、`SettingsScreen.kt`(8) |
| 改深链 | `MainActivity.kt` 常量 + `CourseReminderReceiver`、两个 Provider、`LiquidGlassScaffold` |
| 改更新渠道 / 元数据格式 | `UpdateChannel.kt`、`UpdateMetadata.kt`、`UpdateChecker.kt`、`.github/workflows/main.yml`、`docs/RELEASE_GUIDE.md`、`zhixu-update.json` 生成流程 |
| 涉及 Bitmap | 绘制中的 `Bitmap` 不要同步 `recycle()`（Compose / RenderThread 可能仍在使用）；仅对从未交给 UI 的离屏临时位图立即回收；大图路径遵守 `CourseBackgroundEdgeBlurEngine` 的内存上限 |
| 签名 / 发布 | 正式包使用既有 `debug.keystore` 签名以保证覆盖升级；`applicationId` 不得更改 |

---

## 14. 待核实 / 已知索引缺口

- 根目录下与应用无关的 `.docx/.pdf/.pptx` 文件及 `release/`、`local.properties`：未被 git 跟踪，用途 **【待核实】**，保持原样。
- `docs/LIQUID_GLASS_TECH_DESIGN.md`、`docs/RELEASE_GUIDE.md`、`README.md`：本次未逐字核对其内容与现状一致性，**【待核实】**。
- `data/homework/HomeworkAttachmentDownloader.kt` 的下载器类当前无生产调用方（仅 `LocalFileOpener` 被使用），是否保留 **【待核实】**。
