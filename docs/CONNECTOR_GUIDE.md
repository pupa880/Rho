# Rho 连接器编写规范

Rho 通过统一的虚拟 CLI 工具 `run_command` 暴露所有内置连接器（不启动系统 shell）。新增连接器时应保持核心协议层与 UI 层完全解耦，并遵循以下规范。

- **遵循 CLI 设计规范**：命令结构、帮助文案、参数命名、错误处理与 `--json` 输出遵循 [Command Line Interface Guidelines（clig.dev）](https://clig.dev/)。
- **优先参考开源客户端**：编写连接器时，最有效的起点通常是相关平台仍在维护的开源项目（如第三方 App 客户端），先参考其接口、请求头、登录态与分页实现，再按 Rho 架构接入；记录来源并遵守许可，不能直接照搬不兼容许可的代码。可参考 [Hydrogen（知乎）](https://github.com/zhihulite/Hydrogen)、[TiebaApp（贴吧）](https://github.com/Aur5411/TiebaApp) 和 [c001apk（酷安）](https://github.com/TG-Twilight/c001apk)。

---

## 一、目录与接入清单

核心代码放在 `core/`（禁止依赖 Android UI / Framework），按平台前缀拆分为独立文件，避免单个文件过长：

| 职责 | 位置 | 说明 |
| --- | --- | --- |
| 连接器标识 | `core/model/ConnectorModels.kt` | 在 `ConnectorId` 枚举新增 `commandName`、`label`、`description` |
| 数据模型与 ID 解析 | `core/protocol/<Xxx>Models.kt` | `@Serializable` 模型、链接/ID 解析器 |
| 接口客户端 | `core/protocol/<Xxx>ApiClient.kt` | 基于 `OkHttpClient` 封装请求，复用 `defaultUserAgent` |
| 文本格式化 | `core/protocol/<Xxx>CliFormatters.kt` | 面向 LLM 的精简文本输出与计数/日期格式化 |
| 连接器入口 | `core/protocol/<Xxx>Connector.kt` | 实现 `VirtualCliConnector`（权限、帮助、`quickPrompt`、`execute`、`resolveCachePolicy`） |
| 缓存策略 | `core/protocol/ConnectorCachePolicies.kt` | 集中维护只读命令的 TTL 与归一化缓存 key |
| 仓库注册 | `core/data/RhoRepository.kt` | 初始化 `ApiClient` / `Connector`，注册到 `VirtualCliRouter`，提供凭据读写与登录校验方法 |
| 品牌图标 | `res/drawable/ic_connector_<xxx>.xml` + `ui/components/ConnectorIcon.kt` | 编译期内置静态 VectorDrawable，保留官方原色，禁止运行时拉取 |
| 登录入口 | `MainActivity.kt`（`RhoScreen.ConnectorLogin`） | 优先复用 `ConnectorWebViewLoginScreen` |

---

## 二、图片链接与 `referer` 返回规范

- 协议统一规范为 `https://`（接口返回 `http://` 或 `//` 开头时先转换）。
- 图片链接需要防盗链请求头时，**直接在该链接后紧跟 ` (referer: <url>)`**，不要额外追加解释性提示词，避免浪费 token 或分散模型注意力：

```text
图片（共 2 张）：
  [1] https://wx1.sinaimg.cn/large/xxx.jpg (referer: https://weibo.com/)
  [2] https://i0.hdslb.com/bfs/new_dyn/a.jpg (referer: https://www.bilibili.com/) 1920x1080
```

- 转发原帖/原动态如果带图，也应一并返回图片链接与 `(referer: ...)`。
- **不在图片加载器（Coil / `ImageReader`）里维护硬编码域名→`Referer` 映射表**，保持连接器与图片读取完全解耦。

---

## 三、登录与凭证管理

- **优先复用 WebView 登录**：在 `ui/screens/ConnectorWebViewLoginScreen.kt` 的 `ConnectorWebViewLoginConfigs` 中新增配置：
  - `title`、`loginUrl`
  - `cookieUrl`（实际鉴权 API 地址，只提取该地址适用的 Cookie，禁止合并不同域名的同名 Cookie）
  - `completionHosts`（登录跳转完成后的站点域名，不含登录/SSO 域名）
  - `hasRequiredCookies`（只检查关键登录态 Cookie，如豆瓣 `dbcl2`、虎扑 `euid`/`u`、微博 `SUB`）
  - `initialHint` / `missingCookieHint`
- **登录态保存时机**：SSO 跳转中 Cookie 仍可能更新，跨域同名 Cookie 也可能不同；过早保存或混合覆盖会使持久化凭证与最终登录态不一致，导致后续认证失败。复用 `ConnectorWebSession`，等待跳转到 `completionHosts`、页面加载完成且 Cookie 稳定后，再发起鉴权并加密保存，不能仅凭关键 Cookie 出现就提前保存。跳转或 Cookie 变化时重新等待；鉴权期间若 Cookie 更新，须重新鉴权并保存最新凭证后才能关闭登录页，手动确认也须复用同一路径。
- **等待过程可见**：检测到关键 Cookie 后立即提示「已检测到登录，正在确认，请稍候…」，等待与校验期间将完成按钮切为加载状态，并禁用完成、刷新操作；通过校验并保存后再退出，避免页面已登录却没有反馈。
- **按凭证类型选择鉴权入口**：网页登录 Cookie 与 App Token 分别使用对应的鉴权方式；例如豆瓣网页登录通过 `/mine/` 的服务端个人主页跳转确认会话，不能套用 App 的 `~me` 入口并把拒绝响应误判为 Cookie 过期。
- **客户端身份与 API 会话**：站点要求客户端身份时（如酷安），保持 UA、版本与设备标识一致；服务端下发的 API 会话也须加密保存，并按账号、设备隔离。验证结果按稳定的会话标识绑定，不能用包含续期时间的整段 `Set-Cookie` 文本作标识；只有服务端接受验证结果后才保存复用。
- **按需人机验证**：可能频繁触发验证的平台须在连接器页面明确说明；实际命令遇到服务端验证要求时，询问用户是否前往验证，原工具调用应挂起等待，验证被服务端接受后自动重试原只读请求一次；暂不验证、退出验证页、停止调用或等待超时须结束等待，账号变化不得复用原请求；`run_js` 桥接时，人工等待不计入脚本执行超时。提示须合并、限频，不能只弹窗却提前返回工具错误。不得自动破解验证、反复弹窗或将验证票据暴露给模型；网页登录会话与 API 会话须分开管理。
- **加密存储与隔离**：
  - Cookie / Token 只通过 `CredentialStore`（真机为 `AndroidKeystoreCredentialStore`，单测为 `InMemoryConnectorCredentialStore`）加密保存。
  - **严禁**将任何凭证写入普通 JSON 配置、备份文件、日志、`CliResult.output` 或系统提示词。
  - 在 `ConnectorExecutionContext` 中只通过 `context.readCookie()` 按需读取。
- **无登录态提示**：需要登录的命令在未登录时统一返回 `CliResult.error(CliErrorCode.AUTH_REQUIRED, ...)`。

---

## 四、权限、`quickPrompt` 与帮助文案

- **权限分组（`ConnectorPermission`）**：
  - `id` 使用清晰的 `<group>.<action>` 或 `<action>` 命名；
  - `label` / `description` 面向普通用户，**禁止泄露 CLI 命令字符串**（如不要在描述里写 `bili ...`）；
  - 需要登录的能力标记 `requiresAuth = true`；
  - `ConnectorConfig.enabledPermissions == null` 表示默认启用所有 `defaultEnabled = true` 的权限。
- **`quickPrompt(context)`（渐进式披露）**：
  - 仅在该连接器于当前会话启用时注入系统提示词；
  - 由各连接器定义**一句英文能力描述**（需要区分登录态时附 `(signed in)` / `(anonymous)`），`VirtualCli.buildSystemPromptSection` 统一渲染为 `- \`<cmd>\`: <summary>`；
  - 不在系统提示词中展开子命令列表、参数表、示例或 `--json`，详细用法、输出格式与实时授权状态一律由模型按需通过 `<cmd> -h` 查询（`VirtualCli` 顶部统一说明 `<cmd> -h` 与缓存开关开启时的 `--no-cache`）；
  - `ReadOnlyConnector` 子类只需定义 `override val summary = "..."`（纯公开无需登录的连接器可覆盖 `quickPrompt` 省略登录态标签）。
- **`-h` / `--help` / `help` 分级帮助规范（渐进式披露）**：
  - 根命令无参、`-h`、`--help`、`help` 首行统一为 `<cmd> — <简短描述> (status: signed in|signed out)`（纯公开无登录连接器省略 `(status: ...)`，在 `ReadOnlyConnector` 中设 `showAuthStatus = false`）；
  - 根/组 `-h` 每项只列「命令名 + 实时权限标签 + 简短说明」，**禁止**在第一层索引铺开全量旗标或枚举值，底部统一提示 `Detailed flags and output schema: <cmd> -h`（分组命令为 `<cmd> <group> <subcommand> -h`）；
  - 权限标签统一复用 `cliPermissionTag(...)`：`[allowed]` / `[denied]` / `[auth required]`，不得自定义其他措辞；
  - 有分组的连接器（如 `bili video -h`、`bili user -h`、`bili dynamic -h`）支持分组级帮助，所有叶子命令（含 `mcp` 等动态子命令）均支持 `-h`；
  - 领域专项说明（如股票代码歧义、ID 格式）只挂在对应的叶子命令 `-h`（`ReadCommand.helpNote`），不得无差别追加到所有命令的 `-h`；
  - 叶子命令帮助固定包含：**`Usage:` 行**（必填用 `<...>`，可选用 `[...]`）、**`Flags:` 参数表**（长短名、可选值、默认值与上下限）、**`--json` 精确 Schema 摘要**（与 `@Serializable` 模型字段严格一致，**禁止使用 `...` 省略号**）、以及可缓存命令的 **`--no-cache` 说明**；
  - `ReadOnlyConnector` 子类为每个 `ReadCommand` 填写简短英文 `description`（及按需 `helpNote`）；
  - 所有查询命令建议支持 `--json` 输出结构化对象，翻页流建议统一返回 `items`、`hasMore`、`offset`（或 `cursor`）。
- **`howItWorksText()`**：用通俗中文说明该连接器通过 `run_command` 调用、不会执行系统 shell、凭证本地加密保存。

---

## 五、缓存策略规范（`ConnectorCachePolicies`）

实现 `resolveCachePolicy(args, context)` 时必须遵守：

1. 帮助命令、非法参数、权限不足、未登录（当该命令需登录时）**一律返回 `null`**，让正常 `execute()` 输出标准错误/帮助。
2. 实时推荐流、随机发现流、快速变化的个人状态（如 `bili recommend`、`bili me history`、`hupu home`、`weibo feed`）**一律返回 `null`**。
3. **Key 归一化**：将长短参数（`-p`/`--page`）、默认值、等价 URL/裸 ID（如 `t.bilibili.com/<id>` 与 `<id>`）统一规整到稳定的 `canonicalKey`。
4. 涉及登录态或个性化差异的接口必须设置 `scopeByAuth = true`，避免匿名与登录态缓存串用。

---

## 六、错误处理、网络与测试

- **统一错误码与英文返回格式（`CliErrorCode`）**：`AUTH_REQUIRED`、`PERMISSION_DENIED`、`INVALID_ARGS`、`UNKNOWN_COMMAND`、`NOT_FOUND`、`UPSTREAM_ERROR`。统一通过 `CliResult.error(code, message)` 返回 **`ERR [<CODE>]: <English message>`**，面向 LLM 的错误文案一律使用英文（禁止中文报错、原始堆栈或 HTML 源码）：
  - `INVALID_ARGS`：说明缺失/越界原因并附 `Usage:` 行；
  - `UNKNOWN_COMMAND`：使用 `suggestClosestCommand(...)` 给出拼写建议；
  - `AUTH_REQUIRED` / `PERMISSION_DENIED`：简明告知需登录或在设置中开启对应权限。
- **HTTP 约定**：
  - 使用 `context.defaultUserAgent`（默认 Firefox UA）；
  - 业务接口按需带上站点自己的 `Referer` / `Origin`；
  - 明确设置超时与响应异常捕获，避免返回原始堆栈或 HTML 源码。
- **输出体量与上下文预算控制（列表瘦身 + 大段文本分段 + 硬预算保护）**：
  - **列表项与详情项分层建模（禁止共用胖模型）**：
    - 列表/搜索/评论/信息流命令（如 `search`、`comments`、`videos`、`feed`、`forum`）只返回**索引级摘要字段**：定位 ID、标题/短正文（单条正文/简介在列表模式按上限截断，如搜索简介 ≤ 120 字、动态/帖子/回答列表摘要 ≤ 240 字，评论 ≤ 300 字，并在 `--json` 中标记 `truncated` / `isTruncated` 引导按需查详情）、作者、时间与核心互动数；
    - 媒体字段在列表模式默认只保留计数（如 `picCount` / `imageCount`），**不在列表页批量倾倒十几条完整封面或配图 URL**；完整封面、配图链接与 `(referer: ...)` 归属详情命令（如 `info`、`post`、`detail`、`answer`、`thread`），避免单页列表仅 URL 就占用数千字符；
    - 禁止输出与列表筛选无关的冗余或重复字段（例如重复的 `source`/`verifiedReason`、带长编码参数的站内跳转链接 `pageUrl`、冗余的内部数值 ID 等）。
  - **保守默认条数与硬上限**：
    - 搜索/动态/帖子/回答等列表命令默认 `--limit` 收敛到 **8–10 条**（最高不超过 20 条）；评论/楼层列表默认 **10 条**；热榜等短标题单行榜单可酌情放宽（如 15–20 条）。
  - **大段正文/字幕默认分段（纯文本与 `--json` 一致）**：
    - 对可能返回大段文本的命令（如视频字幕、长回答、专栏长文、长帖首楼），**无论纯文本还是 `--json` 模式都必须默认按 `offset` + `limit`（或默认字符切片）返回部分切片**，并附带 `offset`、`nextOffset`、`totalChars`、`hasMore`（或续读提示），由模型按需续读，**禁止 `--json` 绕过分页直接倾倒全文**；
    - 面向模型的 `--json` 输出一律使用紧凑 JSON（`CoreJson.Default`，禁止 `prettyPrint` 浪费缩进 token）；
    - 对详情页中模型常需判断“是否为空”的关键字段（如视频详情 `desc`、`cover`），使用 `@EncodeDefault(EncodeDefault.Mode.ALWAYS)` 显式序列化，避免默认空串被省略后让模型误判漏抓。
  - **单次输出硬预算保护与可恢复截断（禁止静默截断）**：
    - **任何截断必须在末尾给出明确提示，并确保模型总有途径获取完整内容**：列表项摘要截断须指向对应详情命令（如 `bili video info` / `weibo post` / `zhihu answer` / `tieba thread`），长正文/字幕须支持 `--offset` + `--limit` 分段续读，无独立单条详情接口的评论/楼层列表须支持 `--full` 拉取未截断全文；
    - 单次只读命令输出应控制在合理预算内（推荐列表类 ≤ 4,000 字符、详情/正文切片 ≤ 6,000 字符）；`VirtualCliRouter` 同时提供全局硬预算兜底，超限时在末尾提示缩小 `--limit`、翻页、查详情或通过 `| tail -c +<next>` 续读。
- **时间与媒体字段规范**：
  - 所有返回给模型的发布/创建时间（纯文本与 `--json` 一致）统一通过 `ConnectorTimeFormat.formatUnixSec(...)` 转为本地时区可读字符串 `yyyy-MM-dd HH:mm`，**禁止向模型暴露裸 Unix 时间戳**（内部用于游标时间过滤的原始秒数标记 `@Transient`）；
  - 音视频字幕、弹幕等时间点保留整数秒 `sec: Int` 即可，不输出浮点小数或冗余结束时间；
  - 详情命令（视频详情、动态详情、微博详情、问答/文章/帖子详情）应包含规范化 `https://` 封面/配图字段，并完整解析常见转发/卡片类型（如直播、图文、专栏），避免迫使模型绕开连接器去直连原始接口。
- **工具独立与中性表述**：连接器的帮助文案、错误提示与 `quickPrompt` 不得提及连接器之外的其他工具，也不得写“一律加 `--json`”等强制策略引导。
- **正则与单文件规范**：所有 `Regex` 预编译为常量；单文件接近 ~600–800 行时按职责拆分（模型、解析、格式化、命令路由分离）。
- **单元测试必覆盖**：
  - ID / URL 解析器；
  - 关键响应 JSON 解析（含图片链接 HTTPS 归一化与转发结构）；
  - 格式化输出（含 `(referer: ...)` 格式）；
  - 权限拦截与 `quickPrompt` 动态裁剪；
  - `ConnectorCachePolicies` 的 key 归一化与 `null` 绕过场景。

---

## 七、长数据流查询（Cursor + Scan Budget）规范

对于时间倒序的长数据流（如 B 站 UP 主动态、微博用户时间线等），禁止向 LLM 暴露无上限的「一次性拉取全部」能力。统一复用 `core/protocol/CursorScanBudget.kt`：

- **统一旗标命名**：
  - `--since YYYY-MM-DD` / `--until YYYY-MM-DD`（时间范围）
  - `--keyword, -k <q>`（客户端关键词过滤）
  - `--type, -t <type>`（可选类型过滤）
  - `--max-pages <1..10>`（扫描页数预算：无筛选默认 `1`，有筛选默认 `5`）
  - `--limit, -n`（最大命中条数）
  - `--offset` / `--page`（续扫游标）
- **早停与置顶保护**：
  - 遇到非置顶条目早于 `--since` 时立即早停，避免继续无意义翻页；
  - **置顶动态/置顶帖（`isPinnedOf`）必须跳过早停判定**，防止一条旧置顶导致整条流提前终止。
- **节流与部分成功容错**：
  - 连续翻页之间加短暂间隔（默认 `120ms`）降低风控风险；
  - 第 2 页起若请求失败，返回已扫描命中的部分结果并标记 `hitScanLimit = true`，避免整次查询白跑。
- **统一 `--json` 字段**：除 `items` / `hasMore` / `offset`（或 `page`）外，附带 `pagesScanned`、`scannedCount`、`hitScanLimit`，便于模型判断是否需要用游标续扫或加大 `--max-pages`。
