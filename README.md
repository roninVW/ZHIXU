<p align="center">
  <img src="docs/images/app_icon.png" width="108" height="108" alt="知序 App Icon" />
</p>

<h1 align="center">知序（ZHIXU）</h1>

<p align="center">
  <strong>让学习回归清晰与秩序 — 基于 Jetpack Compose、MIUIX 与 Liquid Glass 光学动效的 Android 课表、作业与考试管理应用</strong>
</p>

<p align="center">
  <a href="https://github.com/roninVW/ZHIXU/releases/latest">
    <img alt="Latest Release" src="https://img.shields.io/github/v/release/roninVW/ZHIXU?style=flat-square&label=Release&color=3B82F6" />
  </a>
  <img alt="Platform" src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B)-3DDC84?style=flat-square" />
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square" />
  <a href="CHANGELOG.md">
    <img alt="Changelog" src="https://img.shields.io/badge/Changelog-v1.5.0-E58B4B?style=flat-square" />
  </a>
</p>

---

## 产品定位与核心功能

**知序（ZHIXU）** 聚焦高校日常学习中最核心的时间与任务组织场景，将课程安排、作业待办、考试追踪、学习附件与轻阅读一言统一在一套流畅克制的移动界面中：

### 1. 智能课表与双来源独立时间管理
- **双视图实时联动**：支持「日历周视图」与「传统课表视图」自由切换，支持跨周课程自动匹配与平滑位移动画。
- **多来源课表同步（数据与时间表严格隔离）**：
  - **超星学习通（整学期课表）**：复用本地学习通会话，按整学期自动拉取课程并直接应用原始节次时间表（保留真实午休、晚休间隔）。
  - **企业微信门户（日程模式）**：支持凭据导入、手动配置与应用内临时本地通道辅助授权，按可配置自然月窗口同步；基于课务类课程自动按 `45 + 10 + 45` 节次模型推导并交叉验证作息表。
  - **考务类真实比例展示**：考务类事件不污染常规节次表，严格按真实起止时间在时间轴上等比伸缩并自动防重叠并排显示。
- **全新课程时间配置面板**：支持按课表来源独立编辑与持久化作息表，采用直接输入式 `HH:mm` 表格与即时校验，保留用户手动修改优先级（检测到新时间表时提示确认，不静默覆盖）。
- **自定义教学周与配色**：支持手动调整当前教学周（1–30 周）并即时刷新课表；支持按课程名称自定义纯色卡片配色。
- **桌面课表 / 作业双微件、课前提醒与系统日历同步**：提供支持当周/下周切换与精准四级课程状态的桌面课表微件，以及按截止时间排序、支持逾期标记与直达详情的桌面作业微件（共享标准 Android 可见刷新与低功耗边界调度机制）；支持按实际节次时间触发的课前上课提醒；支持按真实教学周批量写入 Android 系统日历及按精确事件 ID 一键清除。

### 2. 学习通作业与考试看板
- **作业与考试双管道独立同步**：分别同步课程作业与考试记录，任一接口异常不影响另一方数据；考试记录自动按稳定主键去重并保留已有本地历史记录。
- **默认聚焦待办**：每次进入作业页面默认选中「未完成」筛选（严格排除已提交、已完成与已过期任务），进入后可自由切换其他状态或学科筛选。
- **题目详情与插图解析**：严格限定题目 DOM 范围逐题提取题干、公式、表格、示意图与多图选项，过滤导航、按钮及页面无关装饰图标；打开原始页面时实时重新获取有效链接并校验参数。
- **作业附件 Collection、连续文档预览与科目资料库**：同一作业的多份附件自动归入独立 Collection，多页预览图支持类 PDF 纵向连续阅读（双指缩放、跳页与状态记忆）；「文件」页支持按科目/课程/类型筛选，并支持通过系统 SAF 导入本地文件建立多维关联。

### 3. 动态一言（Hitokoto）与现代光学交互
- **动态一言**：接入 Hitokoto 公开接口，采用思源宋体排版，支持每字符独立随机微漂浮、水面沉浮切换与静置自动放大展示（放大时自动回收小号占位空白，紧凑呈现正文与出处）。
- **渐进模糊顶栏与吸入式标题动画**：采用多层级重叠线性渐变遮罩 **Progressive Blur** 采样真实滚动背景；大标题随滚动以先快后慢的吸入曲线收缩并轻弹性停靠至顶栏。
- **底部 Liquid Glass Dock**：基于 Kyant Backdrop 实时折射与模糊渲染，支持在设置页中微调光学参数，完整适配浅色与深色系统主题及 Monet 动态取色。

### 4. Gitee / GitHub 双渠道应用内安全更新
- 默认通过 **Gitee Releases** 检查更新，同时保留 **GitHub Releases** 作为可选渠道（可在设置页手动切换并记住偏好；双渠道 ETag 与缓存严格隔离，零硬编码 Token）。
- 下载前强制校验 HTTPS 地址，下载 APK 后自动执行 **SHA-256 哈希、包名、版本号与文件大小完整性校验**，校验通过后通过 `FileProvider` 调用 Android 系统官方安装程序。

---

## 界面预览

| 日历周视图课表 | 作业与考试看板 | 设置与 Progressive Blur 顶栏 |
| :---: | :---: | :---: |
| <img src="docs/images/schedule_light.png" width="240" alt="日历周视图" /> | <img src="docs/images/homework_board.png" width="240" alt="作业与考试看板" /> | <img src="docs/images/settings_blur.png" width="240" alt="设置与顶栏渐进模糊" /> |

---

## APK 下载与安装

1. 前往 **[GitHub Releases 最新版本](https://github.com/roninVW/ZHIXU/releases/latest)** 或 **[Gitee Releases](https://gitee.com/Okia114/ZHIXU/releases)**，下载对应版本的 `ZHIXU-<版本号>.apk`（例如 `ZHIXU-1.5.0.apk`）。
2. 在 Android 设备上直接打开 APK 安装（首次安装需授权「安装未知应用」权限）。
3. **升级提示（v1.0.0 → v1.1.0）**：由于 `v1.1.0` 将应用包名正式更名为通用包名 `com.zhixu.app`，无法直接覆盖安装 `v1.0.0`（`com.liquidglass.app`），请全新安装 `v1.1.0`；自 `v1.1.0` 起，后续正式版本均可直接在应用内平滑覆盖更新。

---

## 基本使用说明

1. **同步作业与考试**：进入「作业」页点击右上角登录图标，完成学习通登录后即可自动同步课程作业与考试；进入页面默认展示「未完成」项，点击筛选图标可按状态或学科切换。
2. **同步课表与配置时间**：进入「设置 → 课表获取方式」选择「超星学习通」或「企业微信门户」，并在「课程时间配置」中按来源查看或直接输入修改每节课的起止时间。
3. **管理本地文件**：在作业或考试详情中点击附件「保存到文件」，即可在「文件」页离线查阅与管理。
4. **检查更新**：进入「设置 → 关于知序 · 版本与更新」即可随时检查并下载官方最新 Release。

---

## 技术栈与项目架构

| 层级 | 技术选型 |
| --- | --- |
| 语言与 UI | Kotlin、Jetpack Compose、Material Icons Extended |
| 设计与光学引擎 | MIUIX (`top.yukonga.miuix.kmp`)、Kyant Backdrop & Shapes |
| 本地持久化 | Room (KSP)、Android Keystore (`AES-256-GCM`)、JSON / SharedPreferences |
| 网络与解析 | OkHttp、Jsoup、Kotlin Coroutines & StateFlow |
| 系统兼容 | Android 7.0 (`minSdk = 24`) – Android 17 (`targetSdk = 37`) |

```text
app/src/main/kotlin/com/zhixu/app/
├── core/               # 全局主题、视图模式与基础状态
├── data/
│   ├── auth/           # Keystore AES-256-GCM 加密凭据存储与导入解析
│   ├── hitokoto/       # 一言 API 客户端、缓存与偏好设置
│   ├── homework/       # 学习通作业/考试同步引擎、HTML 详情解析、Room 与附件下载
│   ├── schedule/       # 课表 Provider 抽象、学习通课表同步、门户日程同步与时间推导器
│   ├── update/         # Gitee / GitHub 双渠道更新检查、下载器、SHA-256 校验与系统安装器
│   └── vpn/            # 本地临时辅助通道与目标流量过滤器
├── feature/
│   ├── files/          # 本地附件文件管理页
│   ├── hitokoto/       # 动态一言状态机、排版分段与 Canvas 漂浮渲染
│   ├── homework/       # 作业/考试看板、题目与附件详情、筛选/登录半屏弹窗
│   ├── schedule/       # 日历周视图、传统视图、课程详情/编辑、双源时间配置弹窗
│   ├── settings/       # MIUIX 设置页（主题、课表来源、一言、Dock 光学与更新）
│   └── update/         # 更新日志弹窗与提示横幅
├── navigation/         # 4 页连续横向轨道与悬浮 Liquid Glass Dock
└── ui/                 # Progressive Blur 顶栏、吸入式折叠标题与 MiuixHalfSheet
```

---

## 开发环境与本地构建

### 环境要求
- **JDK**：17 及以上
- **Android SDK**：`compileSdk = 37`，`buildToolsVersion = 36.0.0`

### 构建与测试命令
```bash
# 运行全部 JVM 单元测试
./gradlew :app:testDebugUnitTest

# 构建 Debug APK
./gradlew :app:assembleDebug

# 构建 Release APK（输出位于 app/build/outputs/apk/release/）
./gradlew :app:assembleRelease
```

> 如需在本地私有构建中预设企业微信门户默认域名，可在未纳入 Git 跟踪的 `local.properties` 中添加 `zhixu.portal.host=<你的门户域名>`，或设置环境变量 `ZHIXU_PORTAL_HOST`。

### 版本发布规范
维护者制作并发布正式 Release 请参阅 [docs/RELEASE_GUIDE.md](docs/RELEASE_GUIDE.md)，确保每个 Release 同步附带 `ZHIXU-<versionName>.apk` 与 `zhixu-update.json`。

---

## 权限与隐私说明

| 权限 | 用途说明 |
| --- | --- |
| `INTERNET` / `ACCESS_NETWORK_STATE` | 同步课表、作业、考试、一言与 GitHub Release 更新检查 |
| `REQUEST_INSTALL_PACKAGES` | 应用内校验通过后调用 Android 系统安装程序更新本应用 |
| `POST_NOTIFICATIONS` | 显示前台服务通知（可选） |
| `BIND_VPN_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` | 仅在用户主动启用「企业微信门户临时授权通道」时短暂运行，用于辅助提取本地授权请求头，授权完成后立即停止 |

- 所有账号会话 Cookie、授权令牌、课表与附件数据**仅保存在用户设备本地**（敏感凭据采用 Android Keystore `AES-256-GCM` 加密），不上传至任何第三方统计或中转服务器。
- 应用与开源仓库中不包含任何硬编码 Token、个人账号或私有签名密钥。

---

## 开源致谢与许可证

- 本项目学习通作业看板设计及部分数据解析思路参考了开源项目 [roninVW/xuexitong-tool](https://github.com/roninVW/xuexitong-tool)（MIT License）。
- 界面组件与光学效果基于 [MIUIX](https://github.com/compose-miuix-ui/miuix) 与 [Kyant Backdrop](https://github.com/Kyant0/AndroidLiquidGlass)。
- 文本句子来源：[Hitokoto（一言）](https://hitokoto.cn/)。
- 本项目遵循 MIT License 开源协议。
