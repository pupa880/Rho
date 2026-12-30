<p align="center">
  <img src="design/logo.svg" alt="Rho Logo" width="88" />
</p>

<h1 align="center">Rho</h1>

<p align="center">
  原生 Android（Jetpack Compose + Material 3）AI 对话客户端<br />
  流式富文本 · 交互可视化 · 内置沙箱与连接器 · 本地加密存储
</p>

<p align="center">
  <a href="./LICENSE"><img alt="License: MIT" src="https://img.shields.io/badge/License-MIT-blue.svg" /></a>
  <img alt="Platform: Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84.svg" />
  <img alt="Kotlin 2.5" src="https://img.shields.io/badge/Kotlin-2.5.0-7F52FF.svg" />
  <img alt="Compose" src="https://img.shields.io/badge/Jetpack%20Compose-M3-4285F4.svg" />
</p>

---

## 简介

**Rho** 是一款面向手机竖屏阅读与高频工具调用体验设计的原生 Android LLM 客户端。核心协议层与 UI 层完全解耦，支持 OpenAI 兼容协议与 Responses API、流式输出、富文本与交互式 Widget 渲染，并通过统一的虚拟 CLI 与本地 QuickJS 沙箱将联网、HTTP 请求、图片读取和第三方平台连接器安全地暴露给模型。

## 核心特性

### 1. 模型接入与对话体验
- **双协议支持**：OpenAI Chat Completions（`OPENAI_CHAT`）与 OpenAI Responses API（`OPENAI_RESPONSES`），有状态调用失败时自动回退无状态全量模式。
- **灵活配置**：支持自定义 `Base URL`、可选 `API Key`、自定义请求头（默认注入 Firefox `User-Agent`）、拉取模型列表与连通性测试。
- **品牌图标内置**：模型与连接器品牌图标以静态资源随包内置；模型品牌 SVG 可通过 Gradle / 脚本同步并转换为 VectorDrawable，启动与运行时不联网拉取。
- **后台流式与草稿保护**：前台服务持续接收流式输出；新建会话复用草稿；所有需手动保存的设置页在存在未保存更改时统一拦截返回按钮与系统手势。
- **用量统计与定价**：本地记录请求与 token/调用开销，支持按模型/联网服务配置单价并查看趋势图。

### 2. 富文本与可视化渲染
- **按块虚拟化 Markdown**：基于 GFM，长回复拆分为独立 `LazyColumn` 条目渲染，隔离高频状态读取，保证滑动与流式输出流畅。
- **LaTeX 数学公式**：使用 `jlatexmath-android` 本地排版行内与块级公式。
- **代码块与 HTML 预览**：支持语法高亮、复制、全屏查看与完整 HTML 应用内预览。
- **图片与 SVG**：基于 Coil 3 支持 `http(s)`（静态图、GIF/WebP、SVG）与 `data:image/...`；`svg` 代码块支持静态及动画 SVG（自动剥离 `<script>`），生成中先显示占位状态。
- **内联交互可视化（`rho-widget`）**：内置离线 Preact + hooks + htm 与按需加载的 Chart.js 4.6，可在回复中直接渲染交互式演示、模拟器和图表，并随深浅主题实时切换。

### 3. 内置工具体系

| 工具 | 作用 | 说明 |
| --- | --- | --- |
| `web_search` | 网页搜索 | 支持 DeepSeek、博查（Bocha）、智谱 Web Search、Tavily、Exa、Firecrawl |
| `web_fetch` | 网页抓取 | 提取指定 URL 的可读正文（博查仅搜索） |
| `curl` | 受限直连 HTTP/HTTPS | 无 shell / 无文件 I/O；默认禁用写方法与私网，适合 `llms.txt`、Markdown 与公开 JSON API |
| `read_image` | 图片读取 | 下载并在端侧压缩图片供视觉模型查看（仅视觉模型生效） |
| `run_js` | QuickJS 脚本沙箱 | 端侧 ES2020+（支持顶层 `await`），可桥接 `cli` / `curl` / `web_search` / `web_fetch`，适合批量筛选与聚合 |

### 4. 内置连接器（虚拟 CLI `run_command`）

所有连接器统一通过 `run_command` 暴露（不启动系统 shell），支持细粒度权限开关、分级 `-h` 帮助、只读命令持久化缓存与 `--no-cache` 强制刷新：

| 连接器 | 命令前缀 | 主要能力 | 登录方式 |
| --- | --- | --- | --- |
| **B站** | `bili` | 搜索视频/UP主、推荐与热门、视频详情/相关/字幕/评论/弹幕、UP主投稿/动态/关注列表（遵循隐私设置）、个人历史/收藏/关注动态 | 扫码 / 密码 / 短信（含极验验证与自动续期） |
| **豆瓣** | `douban` | 搜索电影/剧集/图书、Top250 与热门榜单、详情/评分/短评/长评、用户公开主页 | WebView 登录（公开读免登录） |
| **虎扑** | `hupu` | 热榜、首页推荐、专区与帖子列表、搜索、正文/亮评/楼中楼 | WebView 登录（公开读免登录） |
| **微博** | `weibo` | 热搜、搜索微博/用户、热门与关注流、全文/评论/楼中楼、用户主页 | WebView 登录（热搜/单条/评论免登录） |
| **知乎** | `zhihu` | 搜索问题/回答/文章、问题详情与回答列表、回答全文/评论、专栏文章与账号资料 | WebView 登录（需登录查询） |
| **贴吧** | `tieba` | 搜索帖子、吧内帖子列表、帖子正文/楼层/楼中楼、账号资料 | WebView 登录（公开读免登录） |
| **酷安** | `coolapk` | 搜索动态/用户/话题/应用、动态全文/评论/楼中楼、用户与应用详情、账号资料 | WebView 登录 + 按需人机验证（部分读取可免登录） |
| **MCP** | `mcp` | 连接自定义远程 MCP 服务器（Streamable HTTP / SSE），列工具、查 Schema 并调用 | 本地加密 Token / Header |

在「设置 → 工具 → 连接器」中管理登录与权限，再通过会话的工具开关按需启用连接器。

- **登录确认与复用**：网页登录后显示「确认中」与等待提示，校验并加密保存登录态后自动返回；等待期间禁用完成、刷新操作，已保存的有效登录态可在重启后复用。
- **分页与数量限制**：知乎、贴吧、酷安的列表查询默认最多返回 10 条，可用 `--limit` 调整至 1–30 条，并通过页码或游标继续查询；其他连接器的参数与默认值见对应命令帮助。
- **B 站用户关注**：`bili user followings <UID|主页链接> [--page 1] [--limit 10] [--json]` 查询指定用户的关注列表，默认 10 条、最多 30 条；对方设为私密时返回权限错误及站点错误码。
- **酷安人机验证**：酷安可能在登录后仍频繁要求验证。接口要求验证时会询问是否「去验证」或「暂不验证」，当前查询会等待验证，通过后自动重试一次；暂不验证或退出验证页则结束查询。提示会合并、限频，也可从酷安连接器页面手动进入验证。是否放行仍由平台服务端决定，暂不验证不会影响其他连接器。

> 新增连接器请参考 [docs/CONNECTOR_GUIDE.md](docs/CONNECTOR_GUIDE.md)。

### 5. 隐私、安全与数据备份
- **凭据加密**：各平台 Cookie / Token 通过 Android Keystore 本地加密保存，仅在请求执行时注入，**不会发送给模型**，也不写入日志或普通配置。
- **备份与恢复**：支持导出/导入完整 ZIP 备份（会话、设置与持久化附件）。
- **主题与系统提示词**：支持跟随系统、浅色和深色模式。Android 12 及以上版本自动使用系统壁纸动态取色。设置页可查看当前会话实际注入的只读系统提示词区块（未启用连接器时隐藏相关预览）。

## 技术栈

| 分类 | 选型（见 [gradle/libs.versions.toml](gradle/libs.versions.toml)） |
| --- | --- |
| 语言与构建 | Kotlin `2.5.0` · AGP `9.4.0` · Gradle `9.6.0` · Java `21` |
| UI | Jetpack Compose（BOM `2026.12.00`）· Material 3 |
| 网络与序列化 | OkHttp `5.5.1` · kotlinx.serialization `1.13.0` · kotlinx.coroutines `1.11.0` |
| 客户端请求签名 | bcrypt `0.10.2`（酷安） |
| Markdown / 代码 / 公式 | `multiplatform-markdown-renderer` `0.46.0` · Highlights `1.2.0` · JLaTeXMath `0.2.0` |
| 图片 / 矢量 / 二维码 | Coil 3 `3.7.0`（OkHttp / GIF / SVG）· AndroidSVG `1.4` · ZXing `3.6.0` |
| 脚本沙箱 | `quickjs-kt` `1.1.0` |
| 测试 | JUnit `4.13.2` · `kotlinx-coroutines-test` · `quickjs-kt-jvm` |

Android 配置：`minSdk = 26` · `targetSdk = 36` · `compileSdk = 37.2`。

## 目录结构

```text
.
├── app/
│   └── src/
│       ├── debug/              # 真机组件测试与连接器会话回归测试页（仅 Debug 构建）
│       ├── main/java/app/rho/
│       │   ├── MainActivity.kt
│       │   ├── core/
│       │   │   ├── model/      # 会话、提供商、工具、连接器、用量等模型
│       │   │   ├── protocol/   # LLM 协议适配、虚拟 CLI、各平台连接器、curl、QuickJS、MCP、Widget 协议
│       │   │   └── data/       # Repository、JSON 存储、备份、凭据接口、持久化缓存与附件管理
│       │   └── ui/
│       │       ├── components/ # Markdown、代码块、公式、图片、Widget、活动卡片等组件
│       │       ├── data/       # Android Keystore、图片压缩、附件读取
│       │       ├── screens/    # 对话、设置、登录、工具配置、用量统计、HTML/代码预览
│       │       └── theme/      # Material 3 主题
│       └── test/               # 协议、连接器、缓存、沙箱、备份与 Widget 单元测试
├── design/                     # Logo 源文件
├── docs/                       # 开发规范（如 CONNECTOR_GUIDE.md）
├── scripts/                    # 编译期品牌图标同步脚本（sync_brand_icons.py）
├── AGENTS.md                   # 项目工程与 UI 规范
└── LICENSE                     # MIT License
```

## 本地构建与测试

### 环境要求
- JDK 21
- Android Studio / Android SDK（含对应 `compileSdk` 与 Build-Tools）

### 常用命令

```bash
# 运行全部单元测试
./gradlew :app:testDebugUnitTest

# 构建 Debug APK
./gradlew :app:assembleDebug

# 安装 Debug APK 到已连接设备
./gradlew :app:installDebug

# 构建 Release APK（已开启 R8 压缩；正式分发前请替换 signingConfig）
./gradlew :app:assembleRelease

# 仅在新增缺失品牌图标时从 LobeHub 拉取并转换为 VectorDrawable
./gradlew :app:syncMissingBrandIcons
```

> Release 构建默认临时复用 `debug` 签名以便本地测试安装，对外发布前请在 [app/build.gradle.kts](app/build.gradle.kts) 中配置独立的发布签名密钥，且切勿将 keystore 文件提交到仓库。

## 文档

- [连接器编写规范](docs/CONNECTOR_GUIDE.md)
- [开发与设计规范](AGENTS.md)

## 免责声明

内置的第三方平台连接器（B站、豆瓣、虎扑、微博、知乎、贴吧、酷安等）仅用于个人学习与便捷查询，数据版权归对应平台所有；请遵守各平台服务条款与频率限制，勿用于大规模抓取或商业用途。

## 致谢与参考

- 系统图标采用 [Lucide](https://lucide.dev/) 矢量图标集，Markdown 排版参考 [GitHub Primer](https://github.com/sindresorhus/github-markdown-css)。

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。
