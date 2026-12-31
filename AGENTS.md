# Rho 开发与设计规范

## 一、代码编写与工程规范

- **先设计后编码**：有歧义的交互或数据模型先梳理确认，再动手写代码；项目初期不主动补无关文档。
- **分层解耦**：前后端逻辑分离，单模块内按包分层（`core/model`、`core/protocol`、`core/data`、`ui`），核心协议逻辑不依赖 UI 框架。
- **轻量选型与版本策略**：优先轻量方案（如本地 JSON / DataStore、现成 M3 组件），避免过早引入重型依赖；新增或升级依赖时**优先选择当前最新稳定版**（避免沿用过旧基线版本导致后续反复打补丁）。
- **静态资源编译期内置**：不常变化的外部资源（如品牌图标）在编译/脚本阶段拉取转换并随包内置，**禁止在 App 启动或运行时联网拉取**。
- **面向 LLM 的信息统一使用英文**：所有发送给 LLM 的非用户内容——包括系统提示词注入、工具描述与参数说明、工具返回结果、错误码与报错信息等——均须使用英文撰写（仅 UI 面向用户的展示文案使用中文）。
- **容错与回退**：
  - LLM 请求默认启用流式输出；
  - 有状态能力（如 OpenAI Responses `previous_response_id`）失败时自动回退无状态全量模式；
  - 可选字段（如 `apiKey`）允许为空，自定义请求头覆盖默认头（默认注入 Firefox `User-Agent`）；
  - 自动匹配/元数据填充只作预填默认值，**不覆盖用户手动修改**。
- **性能底线**：列表滑动、会话切换和流式输出保持流畅（详细防卡顿守则见第三节）。
- **主线程零同步磁盘 I/O**：文件与 JSON 持久化写入走后台串行 `Dispatchers.IO` 队列，不在 UI 点击回调里同步落盘。
- **控制单文件体量**：单个源码文件一般不超过 **~600–800 行**；接近或超过时按职责拆分为同包或子包文件（如模型、格式化器、子区块组件分离），避免出现千行上帝文件。
- **控制函数参数与嵌套深度**：函数或 Composable 参数超过 **8 个**时，优先归拢为语义清晰、不可变的 `UiState` / `Actions` / `Options` / `Params` 对象；控制流与 UI 布局嵌套一般不超过 **3–4 层**，通过早返回（early return）和提取小函数/子 Composable 保持扁平可读。以上均为常规工程约定而非死板教条，按内聚度与可读性灵活权衡。
- **重构后及时收口**：替换底层库或拆分模块后，及时清理已废弃的旧 Composable 与重复解析逻辑，保持单一事实来源（SSOT）。
- **聊天内容块与内嵌 WebView 约束（SSOT）**：
  - 普通会话与 Agent IM 气泡共用 `ChatContentChunk` 与 `ChatContentChunkBody(itemKey = item.key, ...)`，**禁止**为不同会话形态复制内容渲染分支或在子模型上维护第二套 `key`（`LazyColumn` 项、WebView 池、音频回跳统一以 `ChatListItem.key` 为唯一标识）；
  - 内嵌 WebView 卡片（`rho-widget` / 动画 SVG）统一经 `WidgetWebViewPool.rememberSnapshot(snapshotKey, observeUpdates = ...)` 订阅快照（激活态须传 `observeUpdates = false` 避免后台截图引发重组），并经 `LocalInlineSurfaceColor` / `rememberInlineSurfaceColor()` 与外层容器底色对齐；
  - `rho-widget` / WebView 模板在 `color-scheme: dark` 下须显式设 `html, body { background: var(--bg); }`（禁止 `transparent`，避免 Android Chromium 垫不透明 `#121212` 黑底）；宿主 JS 增强（如 `.seg`、宽 `table` 滚动）只写 `data-*` 属性与 CSS，**禁止** reparent/包裹 Preact 托管的 DOM；运行时导出须先构建统一对象再挂到 `window` 与 `window.hooks`，避免先建别名后覆写导致失步。
- **连接器开发**：编写或修改连接器前，先阅读并遵循 `docs/CONNECTOR_GUIDE.md`。
- **LLM 提示词与 Tool Schema 精简（SSOT）**：
  - 系统提示词与 tool `description` 各守边界，**不重复**同一限制、参数表、桥接列表或端侧实现细节；
  - **只描述能力，不下达指令性策略**：提示词与工具描述只陈述“是什么、能干什么、参数/返回值契约与边界限制”，**禁止**写“某场景必须/优先用 A”“一律加 `--json`”“批量操作须用 `run_js`”等策略引导，把工具选择与并发方式（原生并发 tool calls 或脚本编排）留给模型自行决定；
  - **工具完全独立、杜绝跨工具引用**：工具 A 的介绍、系统提示词与报错信息中**禁止提及工具 B**（避免开关组合不同时出现未启用工具导致模型困惑）；仅桥接类工具（如 `run_js`）按当前会话实际启用开关动态列出自身可用的桥接函数签名；
  - **多工具原生并发执行**：同一轮模型发起多个工具调用时，客户端并发执行并按原顺序汇总结果；
  - **长输出默认分页 + 紧凑输出 + 可读时间**：可能返回大段文本（字幕、长正文、长列表）的工具/连接器，无论纯文本还是 `--json` 模式都应默认返回 `offset` + 部分切片（附 `nextOffset`/`hasMore`/`totalChars`），由模型按需续读，避免一次倾倒全文撑爆上下文；面向模型的 JSON 一律紧凑序列化（不用 `prettyPrint`），发布/创建时间统一转为可读字符串（`yyyy-MM-dd HH:mm`），音视频时间点保留整数秒即可；
  - 参数名已语义化的字段（如 `url`、`query`、`command`）不再堆砌 `description`；模型已熟知的标准工具（如 `curl`）不重复铺陈原生参数；
  - 连接器提示词采用渐进式披露：`VirtualCli` 顶部统一说明已启用连接器可经 `<cmd> -h` 查看命令/参数/授权（以及缓存开关时的 `--no-cache`），各连接器 `quickPrompt` 仅返回一句英文能力描述与登录态（不再展开命令骨架、示例或重复 `--json`）；
  - **底线是保证模型调用与输出准确率**：保留模型无先验的私有契约（围栏名、返回值字段结构、关键易错约束如 `-L`、禁用 `file://`、核心主题变量）。
- **防垃圾数据**：新建操作（如新建会话）采用**草稿复用**，产生实际内容前不写入持久化列表。
- **交付验证**：编译通过后使用 `adb` 安装到真机验证实际效果与截图。
- **UI 测试**：默认采用真机组件隔离测试（test harness），通过独立测试页复用实际业务组件，仅保留待测内容与必要状态。使用 Debug 增量构建，通过 adb 安装、操作和截图验证；涉及页面集成时补充实际入口验证。

## 二、UI 与交互设计规范

- **风格与组件**：采用 Material Design 3，优先使用现成组件；支持**跟随系统 / 浅色 / 深色**主题切换，自定义绘制与语法高亮均跟随应用内主题即时切换。
- **动效与过渡抽象层（SSOT，`app/src/main/java/app/rho/ui/motion/`）**：
  - 页面跳转与页内视图/状态切换（预览 ↔ 源码、折叠区、横幅、图标、Tab、弹层等）均须有克制的过渡动画；**凡是新增或修改 UI 动效，必须优先复用 `app.rho.ui.motion`（[RhoMotion.kt](app/src/main/java/app/rho/ui/motion/RhoMotion.kt) / [RhoMotionComponents.kt](app/src/main/java/app/rho/ui/motion/RhoMotionComponents.kt)），若现有抽象覆盖不到新动效形态，先在 `ui/motion/` 中沉淀通用能力再供业务页调用，禁止在业务页面散落手写 `tween`/缓动/快照缓存样板**。
  - 核心组件选用约定（由 `MotionContractTest` 在单元测试期自动守护）：
    - **条件显隐（报错、提示栏、横幅、测试结果、折叠正文）**：使用 `RhoReveal(value: T?)`（内置退出期快照缓存防闪空）或 `RhoReveal(visible: Boolean)`，禁止裸 `if` 硬切或无参裸 `AnimatedVisibility`；
    - **标准可折叠区块与展开箭头**：使用 `RhoCollapsibleSection` 或 `RhoExpandChevron`（GPU `graphicsLayer` 旋转），禁止使用 `ExpandLess`/`ExpandMore` 双图标硬切；
    - **横向角标 / 工具栏按钮 / 双态图标**：分别使用 `RhoHorizontalBadgeReveal`、`RhoToolbarActionReveal`、`RhoToggleIcon` / `RhoIconCrossfade`；
    - **多 Tab / 多态内容（加载/空态/失败/内容） / 列表项**：分别使用 `RhoTabContent`（自动按方向滑入）、`RhoStateContent`、`LazyItemScope.rhoListItemModifier()`；
    - **全屏弹层与重页面延迟挂载**：全屏弹层（含 `AndroidView`/播放器）复用 `RhoFullscreenModal`；重页面（WebView / 大代码高亮 / 磁盘扫描）订阅 `rememberOverlayTransitionSettled()`（由 `OverlayNavigationHost` 透出），禁止硬编码 `delay(310L)` 猜测转场时长；
    - **含 `AndroidView`/`WebView` 的卡片**：继续用叠层淡入轻缩放替代 `Crossfade` 避免节点 detach 崩溃，非流式态容器复用 `ui/motion/RhoMotion.kt` 的 `rhoPreviewHeightTransition` 平滑过渡高度；列表内文本严禁滥用 `animateContentSize()`。
- **设计 Token 与统一图标体系（SSOT，`ui/theme/RhoTokens.kt` & `ui/icons/RhoIcons.kt`）**：
  - 所有系统图标必须通过 `app.rho.ui.icons.RhoIcons`（编译期内置 Lucide 统一线宽 `1.85f` 矢量）引用，**禁止引入或直接使用 `Icons.Outlined.*` / `Icons.Rounded.*` / `Icons.Filled.*`**（由 `DesignSystemContractTest` 在单测期守护）；
  - 语义颜色优先使用 `RhoThemeTokens.colors`（`success` / `warning` / `info` / `danger` / `selectedContainer` / `activeControlContainer` / `cardContainer`），严禁将 `secondaryContainer` 混用于选中态、提示横幅、状态标签与激活控件；
  - 圆角、图标尺寸与间距统一走 `RhoRadius` / `RhoIconSize` / `RhoSpacing`；设置与管理页统一使用 `RhoSettingsGroup` + `RhoSettingsRow` + `RhoGroupDivider` 分组卡片容器，危险菜单项使用 `RhoDangerMenuItem`，状态标签使用 `RhoStatusPill`，页内横幅使用 `RhoInfoBanner`。
- **按钮形态（克制用图标，宁缺毋滥）**：
  - **高频小按钮 / 工具栏按钮**（发送、停止、复制、重新生成、编辑、思考深度、工具、`+` 等）：**纯图标，不显示文字**；
  - **紧凑行内操作 / 胶囊 / 弹窗与表单常规动作**（如队列「立即发送」、横幅操作、保存、恢复默认、取消、全部重置等语义本身已足够明确的动词）：**纯文字，不强塞冗余小图标**；
  - **图标 + 文字**仅用于需要视觉锚点或辨识动作类别/方向的独立入口（如侧边栏「新建会话」、导出/导入备份、多种登录方式、空态引导等）。
- **字体与图标一致性**：
  - 同一层级字体大小与行高保持统一协调；
  - Markdown 排版与块间距遵循 **GitHub Primer（`github-markdown-css`）** 规范；
  - 可阅读的辅助内容（如思考内容、工具调用栏）**字号与图标大小和正文一致**，通过弱化颜色区分层次，而非缩小字号；
  - 品牌图标保留**官方原色**（单色品牌随主题色），并对不同视觉密度的图标做光学尺寸对齐；
  - 品牌图标匹配优先级：**先按模型 ID 匹配，未命中再按提供商名兜底**；
  - 应用内 Logo 只留主体轮廓与核心元素，不加背景与圆框（桌面图标保留完整卡片样式）。
- **输入栏与悬浮层**：
  - 输入区极简克制，低频切换收进顶栏或弹层；
  - 悬浮圆角输入框：**框体本身纯不透明，圆角外围完全透明**，允许下层内容从圆角后滑过。
  - **键盘避让**：新建带输入框的界面时，表单页优先用 `scrollableForm`（已有滚动容器用 `imeAwareContent`），弹窗用 `FormDialog`，底部面板用 `rememberFormSheetState`。确保当前输入框可见，避免无关按钮随键盘上移。
- **状态与反馈**：
  - **耗时操作反馈**：所有耗时操作从开始到结束都应有清晰的加载、成功或失败反馈，避免空白等待和内容突然刷新；耗时工作放后台，保持主线程与动画流畅，减少布局跳动。
    - 异步操作必须有 UI 反馈，可按场景使用加载指示、按钮禁用、完成或失败提示、状态时间，禁止静默执行。
  - **未保存更改退出确认**：所有需要显式点击保存的设置/编辑页面，在存在未保存更改时必须同时拦截顶栏返回按钮与系统返回手势（`BackHandler`），统一弹出「未保存的更改」确认框（提供「保存 / 不保存 / 取消」，校验未通过时禁用「保存」并提示原因），复用共享 `UnsavedChangesDialog` 组件；
  - **能力裁剪**：当前上下文不支持某项能力时，**直接隐藏对应入口**并附一行小字说明，不保留误导性按钮；
  - **生成中占位**：可渲染产物（如 `svg` 代码块）识别后先显示占位状态（如「正在绘制」），**不直接铺源码**，完成后平滑过渡展示结果。
- **流式阅读与滚动**：
  - 默认不自动下滑打断阅读；发送新消息时滚动置顶当前用户内容；
  - 底部留白按「可见高度 − 最后一轮内容高度」动态计算（短内容保顶、长内容滑到底无多余空白）；
  - 过程信息默认收束（思考最多显示最新 3 行、工具单行显示名称与耗时），完成后折叠为 1 行摘要，按需展开。

## 三、Compose 性能与防卡顿守则

- **严防重组死循环与隐式不稳定默认值**：接入第三方 Composable（如 `mikepenz` 的 `rememberMarkdownState`、`markdownExtendedSpans`、`markdownAnimations` 等）前，务必确认其默认参数是否每次新建未重写 `equals()` 的对象并触发 `LaunchedEffect`/`StateFlow` 重跑；一律显式单例化或 `remember` 稳定引用，**禁止在组合阶段直接写 `mutableStateOf`**，列表内文本禁用默认 `animateContentSize()`。
- **长内容按块虚拟化 + 外层提升环境**：长回复（公式、代码块、长列表、表格）必须按顶层块拆分为独立 `LazyColumn` item，并设置稳定 `key` 与 `contentType` 实现按需渲染与复用；共享的 `CompositionLocalProvider`（如 Markdown 主题、组件槽、划词工具栏）统一提升到列表外层，避免每个 item 重复套壳和分配对象。
- **列表定位一步到位**：切换会话或冷启需定位到目标位置时，先算好目标索引再直接初始化 `LazyListState(firstVisibleItemIndex = ...)`，避免首帧先组合测量第 0 项、下一帧再 `scrollToItem` 抛弃重排。
- **重主页面常驻 + 隔离高频状态读取**：带长列表/富文本的主页面在压入子页面时应常驻底层，仅在顶层对子页面做进退场并用 `graphicsLayer` 延迟读取动画值做过渡，不在 `AnimatedContent` 中销毁重建主页面；软键盘高度、输入框草稿等高频状态用 `derivedStateOf` 或独立子 Composable 隔离，避免牵连整页与列表重组。
- **中英文输入框显式控行高并关字体内边距**：`BasicTextField` 与占位符统一使用紧凑行高、`PlatformTextStyle(includeFontPadding = false)` 和 `LineHeightStyle.Alignment.Center`，避免直接复用大行高正文样式导致光标过长或中英文输入时单行高度跳动。
- **高频回调零 Snapshot 写入**：`onGloballyPositioned` 等随滚动逐像素触发的回调中，使用普通 `remember` 对象保存坐标/尺寸，**禁止写入 `mutableStateOf`**；正则一律预编译，图片/公式位图在后台转为 `ImageBitmap` 后直接缓存，不在组合期反复转换。
- **重渲染隔离并发并限额缓存**：LaTeX（JLaTeXMath）、SVG、语法高亮等重渲染必须放后台线程并做字节上限 LRU 缓存；存在静态全局状态或冷启密集解析的库使用独立 `Dispatchers.Default.limitedParallelism(1)` 串行调度，避免并发竞态或饿死主线程池。
- **性能问题先量化再动手**：排查卡顿优先用 `adb` 实测——`top -H` 与 `dumpsys gfxinfo app.rho` 检查静止态是否 **0% CPU / 0 帧空刷**，再用 `am profile start --sampling` 抓取卡顿帧调用栈精准定位，不靠猜；评估帧耗时时注意区分 Debug 包（含 Compose 调试插桩、未 R8 优化）与 Release 包的差异。

## 四、版本发布流程

- **先写更新文档再打标签**：发布前对照上一个 tag 到当前 HEAD 的 `git log`，整理中文更新说明并写入 `docs/release-notes/v<version>.md`（如 `docs/release-notes/v0.3.0.md`）。发布 workflow 会优先读取该文件作为 GitHub Release 正文；文件缺失时才回退到自动生成的 release notes。
- 发布前更新 `app/build.gradle.kts` 的 `versionName` 与 `versionCode`（`versionCode` 每次发布递增 1）；界面与协议中的版本号统一读取 `BuildConfig.VERSION_NAME`，不得硬编码。
- 版本号提交（如 `chore(release): bump version to 0.3.0`）与发版文档一并提交后，再创建 annotated tag（`git tag -a vX.Y.Z -m "Rho vX.Y.Z"`）并推送到 GitHub 触发 `Android Release` workflow；tag 名带 `-`（如 `v0.3.0-beta.1`）会自动标记为 Pre-release。
