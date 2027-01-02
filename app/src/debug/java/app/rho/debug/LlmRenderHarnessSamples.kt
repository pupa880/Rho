package app.rho.debug

import android.util.Base64
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.RequestTokenUsage
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus

internal fun demoProvider(): ProviderConfig = ProviderConfig(
    id = "demo_provider",
    name = "Claude",
    protocol = LlmProtocolType.OPENAI_CHAT,
    baseUrl = "https://example.com/v1",
    models = listOf(
        ModelConfig(
            id = "claude-sonnet-4-5",
            capabilities = ModelCapabilities(
                contextWindow = 200_000,
                supportsReasoning = true,
                supportsTools = true,
            ),
        ),
    ),
)

private val PLACEHOLDER_IMAGE_DATA_URI: String by lazy {
    val svg = """
        <svg xmlns="http://www.w3.org/2000/svg" width="640" height="240" viewBox="0 0 640 240">
          <rect x="2" y="2" width="636" height="236" rx="14" fill="#F1F3F5" stroke="#CED4DA" stroke-width="2" stroke-dasharray="8 6"/>
          <text x="320" y="128" text-anchor="middle" font-family="sans-serif" font-size="22" fill="#868E96">Markdown 图片空白占位 (640×240)</text>
        </svg>
    """.trimIndent()
    val encoded = Base64.encodeToString(svg.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    "data:image/svg+xml;base64,$encoded"
}

internal fun buildWidgetReproMessages(): List<ChatMessage> {
    val widgetMd = """
可以，可视化工具正好用得上——庶政学这套就是坐标系和函数图。先用它把「纲领×行动」坐标系画出来：

```rho-widget title="庶政学坐标系 · 纲领 × 行动"
<div id="app"></div>
<script>
const FN = {
  pow: {n:'y = xᵃ', f:x=>x, pts:[[1,1,'(1,1) 机械和谐点']], t:'幂函数：过 (1,1)。有单元性的纲领，就有单元性的行动 —— 古典理性主义的乐观。'},
  ln:  {n:'y = ln x', f:x=>Math.log(x), pts:[[1,0,'(1,0)']], t:'对数：过 (1,0)。有纲领反而无行动；x>1 之后才开始“计较”。康德式理性主义 / 启蒙化保守。'},
  exp: {n:'y = eˣ', f:x=>Math.exp(x), pts:[[0,1,'(0,1)']], t:'指数：过 (0,1)。导数还是自己，无意识形态状态；x=0（无纲领）时才有有理的行动。'},
  cos: {n:'y = cos x', f:x=>Math.cos(x), pts:[[0,1,'(0,1) 朴素道德点']], band:true, t:'三角：过 (0,1) 朴素道德点；活动被限制在 [-1,1] 的统治区间里，并且周期性循环。'},
  tan: {n:'y = tan x', f:x=>Math.tan(x), pts:[], t:'断裂：保守者眼中左翼是中心对称图形，左翼自己看是两极断裂 —— 构不成同一张图（视差）。'}
};
const XR=[-3.2,3.2], YR=[-3.2,3.2];

function App(){
  const [k,setK]=useState('pow');
  const ref=useRef(null);
  useEffect(()=>{
    const cv=ref.current; if(!cv) return;
    const dpr=window.devicePixelRatio||1;
    const W=cv.clientWidth||330, H=260;
    cv.width=W*dpr; cv.height=H*dpr;
    const g=cv.getContext('2d');
    g.setTransform(dpr,0,0,dpr,0,0);
    const css=getComputedStyle(document.documentElement);
    const cText=(css.getPropertyValue('--text')||'#ddd').trim();
    const cMuted=(css.getPropertyValue('--text-muted')||'#888').trim();
    const cBord=(css.getPropertyValue('--border')||'#444').trim();
    const cPrim=(css.getPropertyValue('--primary')||'#5b8def').trim();
    const pad=18;
    const X=x=>pad+(x-XR[0])/(XR[1]-XR[0])*(W-2*pad);
    const Y=y=>H-pad-(y-YR[0])/(YR[1]-YR[0])*(H-2*pad);
    const cfg=FN[k];
    g.clearRect(0,0,W,H);
    if(cfg.band){
      g.fillStyle=cPrim; g.globalAlpha=0.12;
      g.fillRect(pad, Y(1), W-2*pad, Y(-1)-Y(1));
      g.globalAlpha=1;
    }
    g.strokeStyle=cBord; g.lineWidth=1; g.globalAlpha=0.28;
    for(let i=-3;i<=3;i++){
      g.beginPath(); g.moveTo(X(i),Y(-3.2)); g.lineTo(X(i),Y(3.2)); g.stroke();
      g.beginPath(); g.moveTo(X(-3.2),Y(i)); g.lineTo(X(3.2),Y(i)); g.stroke();
    }
    g.globalAlpha=1;
    g.strokeStyle=cMuted; g.lineWidth=1.2;
    g.beginPath(); g.moveTo(X(-3.2),Y(0)); g.lineTo(X(3.2),Y(0)); g.stroke();
    g.beginPath(); g.moveTo(X(0),Y(-3.2)); g.lineTo(X(0),Y(3.2)); g.stroke();
    g.fillStyle=cMuted; g.font='10px sans-serif';
    g.textAlign='right'; g.fillText('纲领化 →', W-pad, Y(0)-6);
    g.textAlign='left'; g.fillText('← 去纲领化', pad, Y(0)-6);
    g.fillText('无对价行动 ↑', X(0)+5, Y(3.2)+12);
    g.fillText('有对价行动 ↓', X(0)+5, Y(-3.2)-4);
    g.strokeStyle=cPrim; g.lineWidth=2.2; g.beginPath();
    let prev=null;
    for(let px=0;px<=W;px+=1){
      const x=XR[0]+(px-pad)/(W-2*pad)*(XR[1]-XR[0]);
      let y; try{ y=cfg.f(x); }catch(e){ y=NaN; }
      if(!isFinite(y)||Math.abs(y)>3.6){ prev=null; continue; }
      const sx=X(x), sy=Y(y);
      if(prev && Math.abs(sy-prev[1])>70) prev=null;
      if(prev) g.lineTo(sx,sy); else g.moveTo(sx,sy);
      prev=[sx,sy];
    }
    g.stroke();
    for(let i=0;i<cfg.pts.length;i++){
      const p=cfg.pts[i];
      const px=X(p[0]), py=Y(p[1]);
      g.fillStyle=cText; g.beginPath(); g.arc(px,py,3.6,0,Math.PI*2); g.fill();
      g.font='11px sans-serif';
      const right = px < W*0.62;
      g.textAlign = right ? 'left' : 'right';
      const tx = px + (right ? 9 : -9);
      g.fillStyle=cMuted;
      g.fillText(p[2], tx, py - 9);
    }
  },[k]);
  return html`<div class="stack">
    <div class="seg">
      ${'$'}{Object.keys(FN).map(id=>html`<button key=${'$'}{id} class=${'$'}{k===id?'primary':''} onClick=${'$'}{()=>setK(id)}>${'$'}{FN[id].n}</button>`)}
    </div>
    <canvas ref=${'$'}{ref} style="width:100%;height:260px"></canvas>
    <div class="muted">${'$'}{FN[k].t}</div>
    <div class="muted">横轴：纲领化 ↔ 去纲领化/习俗化　纵轴：无对价行动 ↔ 有对价行动</div>
  </div>`;
}
render(html`<${'$'}{App} />`, document.getElementById('app'));
</script>
```

下方补充几段文字用于上下滚动，验证滚离再滚回后的状态保持与点击响应。

- 测试项 1：直接点击 `y = ln x`、`y = eˣ`、`y = cos x`，再右滑 `.seg` 点击 `y = tan x`
- 测试项 2：向下滚动离开可视区再滚回，确认选中函数保持不变且可立即点击
- 测试项 3：深色与浅色模式下检查卡片背景与气泡/页面背景完全一致

${'$'}${'$'}
y = \tan(x), \quad x \in \left(-\frac{\pi}{2}, \frac{\pi}{2}\right)
${'$'}${'$'}

```svg
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 280 60">
  <rect x="4" y="4" width="272" height="52" rx="10" fill="#F8F9FA" stroke="#CED4DA"/>
  <circle cx="32" cy="30" r="10" fill="#45598A">
    <animate attributeName="cx" values="32;248;32" dur="3s" repeatCount="indefinite"/>
  </circle>
</svg>
```
""".trimIndent()
    return buildList {
        add(
            ChatMessage(
                id = "wr_u1",
                role = MessageRole.USER,
                blocks = listOf(ContentBlock.TextBlock(id = "wr_u1_t", text = "画一个庶政学坐标系交互图")),
            )
        )
        add(
            ChatMessage(
                id = "wr_a1",
                parentId = "wr_u1",
                role = MessageRole.ASSISTANT,
                providerId = "demo_provider",
                modelId = "claude-sonnet-4-5",
                blocks = listOf(ContentBlock.TextBlock(id = "wr_a1_t", text = widgetMd)),
            )
        )
        // Extra turns below so the widget can be scrolled fully offscreen and back.
        for (i in 2..6) {
            add(
                ChatMessage(
                    id = "wr_u$i",
                    parentId = "wr_a${i - 1}",
                    role = MessageRole.USER,
                    blocks = listOf(ContentBlock.TextBlock(id = "wr_u${i}_t", text = "滚动占位消息 #$i")),
                )
            )
            add(
                ChatMessage(
                    id = "wr_a$i",
                    parentId = "wr_u$i",
                    role = MessageRole.ASSISTANT,
                    providerId = "demo_provider",
                    modelId = "claude-sonnet-4-5",
                    blocks = listOf(
                        ContentBlock.TextBlock(
                            id = "wr_a${i}_t",
                            text = "这是用于将上方 `rho-widget` 滚出屏幕的占位段落 #$i。\n\n包含多行文本以便测试滚离屏幕后回收复用和状态保持。",
                        ),
                    ),
                )
            )
        }
    }
}

internal fun buildSpacingFixtureMessages(streamingPlaceholders: Boolean): List<ChatMessage> {
    val bodyBlocks = if (streamingPlaceholders) {
        buildStreamingPlaceholderBlocks()
    } else {
        listOf(ContentBlock.TextBlock(id = "a1_body", text = buildCompletedPlaceholderMarkdown()))
    }

    return listOf(
        ChatMessage(
            id = "u1",
            role = MessageRole.USER,
            blocks = listOf(
                ContentBlock.TextBlock(id = "u1_t", text = "展示一份包含 Markdown 排版与 Rho 各组件空白占位的样例，用来检查上下间距。"),
            ),
        ),
        ChatMessage(
            id = "a1",
            parentId = "u1",
            role = MessageRole.ASSISTANT,
            providerId = "demo_provider",
            modelId = "claude-sonnet-4-5",
            durationMs = 3_420L,
            usage = TokenUsage(
                inputTokens = 1_240,
                outputTokens = 860,
                reasoningTokens = 180,
                totalTokens = 2_100,
            ),
            activityGroupDurations = mapOf("a1_th" to 2_150L),
            blocks = listOf(
                ContentBlock.ThinkingBlock(
                    id = "a1_th",
                    text = "整理标题、正文段落、列表、引用、表格、代码块、LaTeX、SVG 与 rho-widget 占位，按实际对话流排列，便于观察相邻块之间的垂直间距与留白节奏。",
                    durationMs = 1_250L,
                    isStreaming = streamingPlaceholders,
                ),
                ContentBlock.ToolCallBlock(
                    id = "a1_tc",
                    name = "run_command",
                    arguments = """{"command":"demo check --spacing"}""",
                    result = if (streamingPlaceholders) null else "OK: layout spacing fixture ready",
                    protocolOutput = if (streamingPlaceholders) null else "OK: layout spacing fixture ready",
                    durationMs = if (streamingPlaceholders) 0L else 900L,
                    status = if (streamingPlaceholders) ToolCallStatus.RUNNING else ToolCallStatus.DONE,
                ),
            ) + bodyBlocks,
        ),
        ChatMessage(
            id = "u2",
            parentId = "a1",
            role = MessageRole.USER,
            blocks = listOf(
                ContentBlock.TextBlock(id = "u2_t", text = "第二轮用户消息：用来观察上一轮 Footer 与下一轮气泡的间隔。"),
            ),
        ),
        ChatMessage(
            id = "a2",
            parentId = "u2",
            role = MessageRole.ASSISTANT,
            providerId = "demo_provider",
            modelId = "claude-sonnet-4-5",
            durationMs = 24_600L,
            usage = TokenUsage(
                inputTokens = 68_400,
                outputTokens = 3_920,
                reasoningTokens = 2_140,
                totalTokens = 72_320,
                cachedInputTokens = 58_600,
                requestCount = 5,
                lastRequest = RequestTokenUsage(
                    inputTokens = 15_200,
                    outputTokens = 1_180,
                    reasoningTokens = 640,
                    totalTokens = 16_380,
                    cachedInputTokens = 13_800,
                ),
            ),
            blocks = listOf(
                ContentBlock.TextBlock(
                    id = "a2_body",
                    text = "这是第二轮简短回复，用于对照多轮对话之间的整体垂直节奏。",
                ),
            ),
        ),
    )
}

private fun buildCompletedPlaceholderMarkdown(): String = """
# 一级标题：排版与组件间距对照

**图片前的加粗标题，整行都应保持透明背景**
![Markdown 图片空白占位]($PLACEHOLDER_IMAGE_DATA_URI)
图片编号 · `BV1Abc123456`

这是一段普通正文，包含**中文加粗（`inline_code`）**、*斜体*、~~删除线~~、行内公式 ${'$'}E = mc^2${'$'} 以及[参考链接][demo-ref]。重点观察标题到首段、段落到段落的间距。

这是第二段连续正文。按**最新发布（`--sort`）**排序后，这是**「重点」**内容与**注意：**请查看相邻段落行高与段距是否舒服，以及末尾参考链接定义不会引入多余空白。

## 二级标题：多行列表与嵌套层级

- 非有限的；
- 非时间的——也就是所谓永恒；
- 非局域的——也就是普遍的、不受特定位置限制的长列表项，用于直接对照同一点内换行与相邻点之间的视觉间距；
  - 二级嵌套子项 A：同样包含较长说明文字用来观察嵌套项内部换行与父子项间距是否一致
  - 二级嵌套子项 B
- 非遮蔽的——由此与真理性发生关联。

1. 有序列表第一项：检查编号与首行正文基线对齐，以及较长内容自动折行后的悬挂缩进与行距。
2. 有序列表第二项（短项）。
3. 有序列表第三项，包含 `code_pill` 与多行说明文字用于验证项间间距始终大于项内换行间距。

### 三级标题：无空行紧邻与标题层级

#### 四级标题：与三级标题及正文对比

##### 五级标题：中等字重小节

###### 六级标题：最小级别标题

### 无空行紧接正文的小标题
这一行紧贴在三级标题下面（源码中间没有空行），用于检查同一 Markdown chunk 内标题到正文、以及正文两行之间的间距是否清晰自然。

核心要点如下（无空行紧接列表）：
- 紧跟在引导句下方的无序列表第一项
- 紧跟在引导句下方的无序列表第二项

> 单段引用块：检查引用竖线与上下段落的距离，以及引用内部折行后的行高是否与正文一致。
>
> 引用块第二段：验证空 `>` 行后的段间留白。

---

### 三级标题：表格与图文混排

| 组件 | 类型 | 状态 |
| :--- | :---: | ---: |
| Markdown | 正文 / 表格 | `ready` |
| SVG / LaTeX | 矢量 / 公式 | `placeholder` |
| `rho-widget` | 空白占位 | `160dp` |

**行内大图前的标题** ![示例]($PLACEHOLDER_IMAGE_DATA_URI) 图片编号 · `BV1Abc123456`

### 三级标题：代码块与 LaTeX 占位

上方过渡段落，用来观察「正文 → 代码块」的间距。

```kotlin
// 代码块占位（超过 10 行，可验证内部滚动与边界锁定）
fun placeholderSpacingCheck(gapDp: Int = 8): String {
    val lines = buildList {
        add("line 01: header spacing = ${'$'}gapDp dp")
        add("line 02: body padding = 12 dp")
        add("line 03: max visible lines = 10")
        add("line 04: per-gesture nested scroll lock")
        add("line 05: drag inside code block consumes y")
        add("line 06: reaching bottom stops cleanly")
        add("line 07: fling momentum stays inside")
        add("line 08: lift finger then drag again")
        add("line 09: outer chat list takes over")
        add("line 10: symmetric behavior at top edge")
        add("line 11: horizontal scroll unaffected")
        add("line 12: short blocks still pass through")
        add("line 13: syntax highlighting runs async")
        add("line 14: scrollbar reflects exact offset")
        add("line 15: bottom fade hides at maxValue")
        add("line 16: tail line check A")
        add("line 17: tail line check B")
        add("line 18: tail line check C")
    }
    return lines.joinToString("\n")
}
```

中间过渡段落，用来观察「代码块 → 正文」与「正文 → LaTeX 公式」上下是否对称。

${'$'}${'$'}
\int_{-\infty}^{+\infty} e^{-x^2}\,dx = \sqrt{\pi}
${'$'}${'$'}

### 三级标题：SVG 与 rho-widget 空白占位

上方过渡段落，用来观察「正文 → SVG 卡片」的间距。

```svg
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 360 120">
  <rect x="4" y="4" width="352" height="112" rx="10" fill="#F8F9FA" stroke="#CED4DA" stroke-width="1.5" stroke-dasharray="6 4"/>
  <text x="180" y="65" text-anchor="middle" font-family="sans-serif" font-size="14" fill="#6C757D">SVG 空白占位 (360×120)</text>
</svg>
```

中间过渡段落，用来观察「SVG 卡片 → rho-widget」的间距。

```rho-widget title="rho-widget 空白占位" height="150"
<div class="card" style="height:140px;display:flex;align-items:center;justify-content:center;border-style:dashed;color:var(--text-muted)">
  rho-widget 空白占位 (140px)
</div>
```

```rho-widget title="rho-widget 空白占位（紧邻）" height="120"
<div class="card" style="height:110px;display:flex;align-items:center;justify-content:center;border-style:dashed;color:var(--text-muted)">
  紧邻上一个 widget 的空白占位 (110px)
</div>
```

末尾收尾段落，用来观察最后一个组件到 `AssistantFooter`（用量与操作栏）的间距。

[demo-ref]: https://example.com
""".trimIndent()

private fun buildStreamingPlaceholderBlocks(): List<ContentBlock.TextBlock> = listOf(
    ContentBlock.TextBlock(
        id = "a1_s_intro",
        text = """
# 一级标题：流式占位态对照

切换为「流式占位中」后，下方各组件保持未闭合状态，用于检查生成中空白占位卡的布局与间距。
""".trimIndent(),
    ),
    ContentBlock.TextBlock(
        id = "a1_s_code",
        text = """
```kotlin
// 流式代码块占位
fun streamingCodePlaceholder() {
    val status = "generating..."
""".trimIndent(),
    ),
    ContentBlock.TextBlock(
        id = "a1_s_latex",
        text = """
${'$'}${'$'}
\sum_{n=1}^{\infty} \frac{1}{n^2} = \frac{\pi^2}{6}
""".trimIndent(),
    ),
    ContentBlock.TextBlock(
        id = "a1_s_svg",
        text = """
```svg
<svg viewBox="0 0 360 120">
  <rect x="4" y="4" width="352" height="112"
""".trimIndent(),
    ),
    ContentBlock.TextBlock(
        id = "a1_s_widget",
        text = """
```rho-widget title="rho-widget 流式占位" height="168"
<div class="card">
  streaming placeholder...
""".trimIndent(),
    ),
)
