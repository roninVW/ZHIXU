# 知序（ZHIXU）

<p align="center">
  <strong>一款基于 Jetpack Compose + MIUIX + Liquid Glass Dock 的现代 Android 校园课表与学习通作业管理应用</strong>
</p>

<p align="center">
  <a href="https://github.com/roninVW/ZHIXU/releases/latest">
    <img alt="Latest Release" src="https://img.shields.io/github/v/release/roninVW/ZHIXU?style=flat-square&label=Release" />
  </a>
  <img alt="Platform" src="https://img.shields.io/badge/Platform-Android%207.0%2B%20(API%2024%2B)-3DDC84?style=flat-square" />
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square" />
</p>

---

## 核心特性

### 1. 多校课表与自定义教学周
- **双视图实时联动**：支持「日历周视图」与「传统课表视图」无缝切换，内置跨周课程识别与平滑位移动画。
- **多学校课表获取（数据严格隔离）**：
  - **攀枝花学院（智行门户）**：支持企业微信授权、应用内临时 VPN 捕获 / 导入 `cookies.json` / 手动凭据，按可配置自然月范围后台增量同步。
  - **重庆交通大学（教务课表）**：复用同一套企业微信凭据与加密存储，请求教务课表接口并解析完整课程字段（课程名、任课教师、教学楼与教室合并、多班级 `ktmc`、考核方式 `khfs`、备注、节次 `classTime` 与精确周次 `classWeekDetails`）。
  - 切换学校获取方式不会覆盖另一所学校的同步数据，也绝不会删除用户手动添加的课程。
- **用户自定义教学周**：支持在设置页或课表顶部周次徽章中手动输入/选择当前教学周（1–30 周），持久化保存，修改后立即按周次明细筛选课表，无需重新请求接口。
- **课程视觉与时间自定义**：支持按课程名称独立自定义纯色配色并持久化保存；完整展示教室地点；支持自定义每日节次数量、时段与午晚分隔线。

### 2. 学习通作业看板与本地文件管理
- **全量作业聚合**：内置学习通 WebView 扫码/账密登录获取会话 Cookie，异步聚合全部课程未交/已交/已截止作业，按紧急度分组展示倒计时与状态徽章。
- **题目详情与插图解析**：准确过滤学习通页面框架图标与 Logo，保留题干公式、示意图及多图选项对齐展示。
- **附件管理与双向跳转**：支持附件异步下载、本地 Room 数据库持久化、按文件类型筛选管理，以及「作业详情 ↔ 本地文件」双向联动。

### 3. 动态一言（Hitokoto）与交互体验
- **动态一言顶栏**：接入官方 Hitokoto JSON API，搭配思源宋体排版、字符失重微漂浮、水面沉浮模糊切换与 10 秒静置标题接替效果；提供 4 项独立持久化开关。
- **混合光学 UI 架构**：融合 **MIUIX** 界面组件、渐进高斯模糊顶栏（80px 羽化）、标题一镜到底折叠动画、底部 **Backdrop Liquid Glass Dock**（支持光谱色散、折射与模糊实时调参），以及全局统一支持下拉手势关闭的 `MiuixHalfSheet`。

### 4. GitHub 应用内安全更新
- **官方 Releases 接口检查**：基于 OkHttp 异步访问 GitHub REST API（支持 `ETag` / `If-None-Match` 缓存，零硬编码 Token），严格依据整型 `versionCode` 比对版本，忽略 Draft 与 Pre-release。
- **7 项安装前完整性校验**：流式下载 APK（实时进度、速率与取消支持）后，自动校验文件大小、`zhixu-update.json` SHA-256、GitHub Asset Digest、包名与版本号；任一校验失败立即删除文件，通过 `FileProvider` 调起 Android 系统官方安装程序。

---

## 技术栈

| 模块 | 技术选型 |
| --- | --- |
| UI 框架 | Kotlin + Jetpack Compose + Material Icons Extended |
| 视觉组件 | MIUIX (`top.yukonga.miuix.kmp`) + Kyant Backdrop (`Liquid Glass`) |
| 持久化 | Room (KSP) + 本地加密凭据存储（Android Keystore AES-256-GCM） + JSON / SharedPreferences |
| 网络与解析 | OkHttp + Jsoup + Kotlin Coroutines / StateFlow |
| 最低 / 目标版本 | Android 7.0 (`minSdk = 24`) / Android 17 (`targetSdk = 37`) |

---

## 快速下载与安装

1. 前往 [Releases 页面](https://github.com/roninVW/ZHIXU/releases/latest) 下载最新的 `ZHIXU-<版本号>.apk`。
2. 在 Android 设备上直接安装（首次安装需允许「安装未知应用」权限）。
3. 安装后可在应用内 **设置 → 关于知序 · 版本与更新** 中随时检查并更新至最新版本。

---

## 本地构建与测试

### 环境要求
- JDK 17+
- Android SDK（Build Tools 36.0.0）

### 常用命令
```bash
# 运行全部 JVM 单元测试
./gradlew :app:testDebugUnitTest

# 构建 Debug APK
./gradlew :app:assembleDebug

# 构建 Release APK
./gradlew :app:assembleRelease
```

---

## 项目结构

```text
app/src/main/kotlin/com/liquidglass/app/
├── core/               # 全局状态与主题/视图模式配置
├── data/
│   ├── auth/           # Keystore AES-256-GCM 加密凭据存储与抓包解析
│   ├── hitokoto/       # 一言 API 客户端、缓存与偏好持久化
│   ├── homework/       # 学习通作业爬虫、详情解析、Room 数据库与附件下载
│   ├── schedule/       # ScheduleProvider 抽象、智行门户与重庆交通大学课表客户端/解析器
│   ├── update/         # GitHub Release 检查、APK 流式下载、7 项校验与系统安装器
│   └── vpn/            # 应用内临时本地 VPN 通道与目标流量过滤
├── feature/
│   ├── files/          # 本地附件文件管理页面
│   ├── hitokoto/       # 动态一言 ViewModel 与水面/漂浮动画组件
│   ├── homework/       # 作业看板、题目详情页与筛选/登录半屏弹窗
│   ├── schedule/       # 周视图、传统视图、课程详情、教学周选择与授权弹窗
│   ├── settings/       # MIUIX 设置页面（主题、多校课表、一言、Dock 光学与更新）
│   └── update/         # 更新 ViewModel、Markdown 日志弹窗与轻提示横幅
├── navigation/         # 4 页连续横向轨道与悬浮 Liquid Glass Dock
└── ui/                 # 渐进模糊顶栏、一镜到底折叠标题与统一手势关闭 MiuixHalfSheet
```

---

## 版本发布规范

维护者发布新版本时请遵循 [docs/RELEASE_GUIDE.md](docs/RELEASE_GUIDE.md)，确保每个正式 Release 均附带 `ZHIXU-<versionName>.apk` 与校验元数据 `zhixu-update.json`。

---

## 隐私与安全说明

- 所有校园授权凭据与会话 Cookie 仅保存在设备本地（门户凭据经 Android Keystore AES-256-GCM 加密），不会上传至任何第三方服务器。
- 应用内不包含任何硬编码 GitHub Token 或私有密钥。
- 学习通作业同步模块默认仅同步作业数据，不主动抓取考试内容。
