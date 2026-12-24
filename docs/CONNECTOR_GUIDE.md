# Rho 连接器编写规范

Rho 通过统一的虚拟 CLI 工具 `run_command` 暴露所有内置连接器（不启动系统 shell）。新增连接器时应保持核心协议层与 UI 层完全解耦，并遵循以下规范。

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
  - `cookieDomains`（覆盖主站、移动端与登录域名）
  - `hasRequiredCookies`（只检查关键登录态 Cookie，如豆瓣 `dbcl2`、虎扑 `euid`/`u`、微博 `SUB`）
  - `initialHint` / `missingCookieHint`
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
- **`quickPrompt(context)`**：
  - 仅在该连接器于当前会话启用时注入系统提示词；
  - 必须按 `context.hasPermission(...)` 动态裁剪，只列出当前已授权的紧凑命令骨架；
  - 统一使用 `### \`<cmd>\` (<authStatus>)` 标题加精简 `- <cmd> ...` 行格式，不要重复写 `Common examples`、冗余 `Overview` 或每行重复的 `[--json]`（公共 `--json` / `--no-cache` 说明已上提到 `VirtualCli.buildSystemPromptSection` 顶部）；
  - 不要在 `quickPrompt` 或 `VirtualCli.buildSystemPromptSection` 中写入 `-h`，避免模型无谓多跑一轮帮助查询。
- **`-h` / `--help` / `help` 分级帮助规范**：
  - 根命令无参、`-h`、`--help`、`help` 必须返回完整命令索引，并实时标注每项授权状态：`[allowed]` / `[denied]` / `[auth required]`；
  - 有分组的连接器（如 `bili video -h`、`bili user -h`）支持分组级帮助，所有叶子命令支持 `<cmd> -h`；
  - 叶子命令帮助固定包含：**`Usage:` 行**（必填用 `<...>`，可选用 `[...]`）、**`Flags:` 参数表**（长短名、可选值、默认值与上下限）、**`--json` 返回 Schema 摘要**（至少列出顶层与关键元素字段名，便于 `run_js` 的 `cliJson(...)` 直接写代码）；
  - 参数缺失或越界时返回 `INVALID_ARGS` 并附带 `Usage:` 行；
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

- **统一错误码（`CliErrorCode`）**：`AUTH_REQUIRED`、`PERMISSION_DENIED`、`INVALID_ARGS`、`UNKNOWN_COMMAND`、`NOT_FOUND`、`UPSTREAM_ERROR`。
- **未知命令提示**：使用 `suggestClosestCommand(...)` 给出拼写建议。
- **HTTP 约定**：
  - 使用 `context.defaultUserAgent`（默认 Firefox UA）；
  - 业务接口按需带上站点自己的 `Referer` / `Origin`；
  - 明确设置超时与响应异常捕获，避免返回原始堆栈或 HTML 源码。
- **文本输出体量控制**：列表命令限制单页数量（如 `--limit`），长简介/评论适当截断并给出翻页/详情提示（如 `--page` / `--offset` / `detail`）。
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
- **统一 `--json` 字段**：除 `items` / `hasMore` / `offset`（或 `page`）外，附带 `pagesScanned`、`scannedCount`、`hitScanLimit`，便于 LLM 判断是否需要用游标续扫或加大 `--max-pages`。
- **复杂聚合走 `run_js`**：需要统计频率、去重、跨平台关联等重过滤时，通过 `cliJson(...)` 下推到 QuickJS 沙箱消化，只将精简结果返回给对话上下文。
