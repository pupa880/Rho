package app.rho.debug

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.ThemeMode
import app.rho.core.model.ToolCallStatus
import app.rho.ui.components.ActivityGroupCard
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.groupContentBlocks
import app.rho.ui.screens.chat.CHAT_LIST_BOTTOM_EXTRA_PADDING
import app.rho.ui.screens.chat.CHAT_LIST_TOP_PADDING
import app.rho.ui.screens.chat.ChatComposerOverlaySection
import app.rho.ui.screens.chat.ChatComposerState
import app.rho.ui.screens.chat.ChatInputActions
import app.rho.ui.screens.chat.ChatInputCapabilities
import app.rho.ui.screens.chat.ChatListItem
import app.rho.ui.screens.chat.ChatScrollCallbacks
import app.rho.ui.screens.chat.ChatScrollConfig
import app.rho.ui.screens.chat.QueuedChatMessage
import app.rho.ui.screens.chat.UserBubbleItem
import app.rho.ui.screens.chat.computeChatItemTopSpacing
import app.rho.ui.screens.chat.mergeQueuedMessages
import app.rho.ui.screens.chat.rememberChatScrollController
import app.rho.ui.theme.RhoTheme

class ChatUxHarnessActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val startPinnedStream = intent.getBooleanExtra("pinned_stream", false)
        setContent {
            RhoTheme(themeMode = ThemeMode.LIGHT) {
                if (startPinnedStream) {
                    PinnedStreamJitterHarnessScreen()
                } else {
                    ChatUxHarnessScreen()
                }
            }
        }
    }
}

@Composable
private fun ChatUxHarnessScreen() {
    val density = LocalDensity.current
    val composerState = remember { ChatComposerState() }
    val focusRequester = remember { FocusRequester() }
    val interactionSource = remember { MutableInteractionSource() }
    var overlayHeightPx by remember { mutableIntStateOf(0) }
    var statusText by remember { mutableStateOf("待测状态：就绪") }
    var isStreaming by remember { mutableStateOf(true) }
    var queued by remember {
        mutableStateOf(
            listOf(
                QueuedChatMessage(
                    id = "q1",
                    blocks = listOf(ContentBlock.TextBlock(id = "qb1", text = "顺便把他的置顶动态也总结一下")),
                ),
                QueuedChatMessage(
                    id = "q2",
                    blocks = listOf(ContentBlock.TextBlock(id = "qb2", text = "还有 2025 年最新一期重点")),
                ),
            )
        )
    }

    val quotedUserMessage = remember {
        ChatMessage(
            id = "u_quoted",
            role = MessageRole.USER,
            blocks = listOf(
                ContentBlock.TextBlock(id = "ut1", text = "对比一下 "),
                ContentBlock.QuoteBlock(id = "uq1", text = "片子/"),
                ContentBlock.TextBlock(id = "ut2", text = " 和 "),
                ContentBlock.QuoteBlock(
                    id = "uq2",
                    text = "默认语言参数用错了：必须显式传入 --lang ai-zh，否则拿不到。",
                ),
                ContentBlock.TextBlock(id = "ut3", text = " 以及 "),
                ContentBlock.QuoteBlock(
                    id = "uq3",
                    text = "我把他的内容全都翻了一遍。先说一个技术上的小插曲：字幕其实一直都在，问题出在参数上——默认 --lang zh-CN 会返回 UPSTREAM_ERROR，必须显式传 --lang ai-zh；老视频的字段是 text 而非 content。改完这个，2023 年的老视频字幕全都能拿到。\n\n另外他还整理了从0到1咨询盈利篇、沙龙到大会盈利篇、C端变现逻辑1-8、商业规划与落地篇等超过 150 期实战内容，每一期都围绕具体客群定位、获客转化与复购交付闭环展开拆解，信息密度极高，值得逐篇对照整理成完整知识地图。",
                ),
                ContentBlock.TextBlock(id = "ut4", text = " 这三段哪个更重要？"),
            ),
        )
    }

    val fullToolOutput = remember {
        (1..80).joinToString("\n") { idx ->
            "[$idx] 实战系列第 $idx 期字幕正文：先定客群再做交付闭环，详细拆解步骤与复盘记录。"
        }
    }
    var replayToken by remember { mutableIntStateOf(0) }
    var simStreaming by remember { mutableStateOf(false) }
    var simBlocks by remember { mutableStateOf<List<ContentBlock>>(emptyList()) }
    var simDurationMs by remember { mutableLongStateOf(108_000L) }
    var simStageLabel by remember { mutableStateOf("静态已完成态") }

    val staticCompletedBlocks = remember(fullToolOutput) {
        listOf(
            ContentBlock.ThinkingBlock(id = "th1", text = "先检查 bili CLI 命令与字幕字段结构", durationMs = 3_800L),
            ContentBlock.TextBlock(id = "tx1", text = "先确认命令能力和字幕能不能拿到，再把老视频全量拉出来。"),
            ContentBlock.ToolCallBlock(
                id = "tc1",
                name = "run_command",
                arguments = """{"command":"bili video subtitle BV1xx --lang zh-CN"}""",
                result = "ERR [UPSTREAM_ERROR]: subtitle language zh-CN unavailable",
                protocolOutput = "ERR [UPSTREAM_ERROR]: subtitle language zh-CN unavailable",
                durationMs = 4_200L,
                status = ToolCallStatus.ERROR,
            ),
            ContentBlock.ToolCallBlock(
                id = "tc2",
                name = "run_command",
                arguments = """{"command":"bili video subtitle BV1xx --lang ai-zh"}""",
                result = fullToolOutput.take(360) + "\n…",
                protocolOutput = fullToolOutput,
                durationMs = 4_800L,
                status = ToolCallStatus.DONE,
            ),
            ContentBlock.TextBlock(id = "tx2", text = "字幕其实能拿到。之前我按 content 字段解析，老视频返回的是 text 字段，所以我把 content 拼成了空串。"),
            ContentBlock.ToolCallBlock(
                id = "tc3",
                name = "run_command",
                arguments = """{"command":"bili user search 12345 实战"}""",
                result = "找到 150+ 期实战系列视频列表…",
                protocolOutput = fullToolOutput,
                durationMs = 16_000L,
                status = ToolCallStatus.DONE,
            ),
            ContentBlock.TextBlock(id = "tx3", text = "系列确实很多（咨询盈利篇、沙龙到大会盈利篇、C端变现逻辑1-8……）。现在我抓其中最关键几期的完整字幕。"),
            ContentBlock.ToolCallBlock(
                id = "tc4",
                name = "run_command",
                arguments = """{"command":"bili subtitle batch --lang ai-zh"}""",
                result = "批量拉取完成（共 4 期）\n" + fullToolOutput.take(280) + "\n…",
                protocolOutput = fullToolOutput,
                durationMs = 79_200L,
                status = ToolCallStatus.DONE,
            ),
            ContentBlock.TextBlock(
                id = "tx_final",
                text = "我把他的内容全都翻了一遍。问题出在参数上——必须显式传入 --lang ai-zh，老视频字段是 text。\n\n一、系列地图（共 150+ 期）\n1. 从0到1咨询盈利篇（2023-09~10）\n2. 沙龙到大会盈利篇（2023-11）\n3. C端变现逻辑 1-8（2024-01）",
            ),
        )
    }

    LaunchedEffect(replayToken) {
        if (replayToken == 0) {
            simStreaming = false
            simBlocks = staticCompletedBlocks
            simDurationMs = 108_000L
            simStageLabel = "静态已完成态"
            return@LaunchedEffect
        }
        simStreaming = true
        simDurationMs = 0L
        simBlocks = emptyList()

        // Stage 1: Thinking streaming
        simStageLabel = "阶段1：思考中"
        val think1 = "先确认 bili CLI 支持哪些子命令，以及老视频字幕接口返回的字段名是什么。"
        for (len in 6..think1.length step 8) {
            simBlocks = listOf(ContentBlock.ThinkingBlock(id = "th1", text = think1.take(len), durationMs = 1200L, isStreaming = true))
            simDurationMs += 200L
            delay(180L)
        }
        val th1Done = ContentBlock.ThinkingBlock(id = "th1", text = think1, durationMs = 1_800L, isStreaming = false)

        // Stage 2: Intermediate text 1 streaming -> previous thinking collapses above it
        simStageLabel = "阶段2：正文1（上方思考已折叠）"
        val note1 = "先确认命令能力和字幕能不能拿到，再把老视频全量拉出来。"
        for (len in 4..note1.length step 4) {
            simBlocks = listOf(th1Done, ContentBlock.TextBlock(id = "tx1", text = note1.take(len)))
            delay(120L)
        }
        val tx1Done = ContentBlock.TextBlock(id = "tx1", text = note1)
        delay(900L)

        // Stage 3: Tool call starts below text 1 as a new independent ActivityGroup
        simStageLabel = "阶段3：正文1下方继续调工具"
        val tc1Run = ContentBlock.ToolCallBlock(
            id = "tc1",
            name = "run_command",
            arguments = """{"command":"bili video subtitle BV1xx --lang zh-CN"}""",
            status = ToolCallStatus.RUNNING,
        )
        val tc2Run = ContentBlock.ToolCallBlock(
            id = "tc2",
            name = "run_command",
            arguments = """{"command":"bili video subtitle BV1xx --lang ai-zh"}""",
            status = ToolCallStatus.RUNNING,
        )
        simBlocks = listOf(th1Done, tx1Done, tc1Run, tc2Run)
        simDurationMs = 3_600L
        delay(1_800L)

        val tc1Err = tc1Run.copy(
            status = ToolCallStatus.ERROR,
            durationMs = 1_400L,
            result = "ERR [UPSTREAM_ERROR]: subtitle language zh-CN unavailable",
            protocolOutput = "ERR [UPSTREAM_ERROR]: subtitle language zh-CN unavailable",
        )
        val tc2Done = tc2Run.copy(
            status = ToolCallStatus.DONE,
            durationMs = 1_800L,
            result = fullToolOutput.take(360) + "\n…",
            protocolOutput = fullToolOutput,
        )
        simBlocks = listOf(th1Done, tx1Done, tc1Err, tc2Done)
        simDurationMs = 5_400L
        delay(500L)

        // Stage 4: Progress text 2 arrives -> th1 + tx1 + tc1/tc2 collapse into one summary bar above text 2
        simStageLabel = "阶段4：正文2（前序全部上收为1条）"
        val note2 = "字幕其实能拿到。之前我按 content 字段解析，老视频返回的是 text 字段，现在直接批量拉全量。"
        for (len in 6..note2.length step 6) {
            simBlocks = listOf(th1Done, tx1Done, tc1Err, tc2Done, ContentBlock.TextBlock(id = "tx2", text = note2.take(len)))
            delay(110L)
        }
        val tx2Done = ContentBlock.TextBlock(id = "tx2", text = note2)
        delay(900L)

        // Stage 5: Second tool round below text 2 while top summary bar stays visible above text 2
        simStageLabel = "阶段5：正文2下方再调工具（上方总条保留）"
        val tc3Run = ContentBlock.ToolCallBlock(
            id = "tc3",
            name = "run_command",
            arguments = """{"command":"bili subtitle batch --lang ai-zh"}""",
            status = ToolCallStatus.RUNNING,
        )
        simBlocks = listOf(th1Done, tx1Done, tc1Err, tc2Done, tx2Done, tc3Run)
        simDurationMs = 8_200L
        delay(1_800L)

        val tc3Done = tc3Run.copy(
            status = ToolCallStatus.DONE,
            durationMs = 2_800L,
            result = "批量拉取完成\n" + fullToolOutput.take(260) + "\n…",
            protocolOutput = fullToolOutput,
        )
        simBlocks = listOf(th1Done, tx1Done, tc1Err, tc2Done, tx2Done, tc3Done)
        simDurationMs = 11_000L
        delay(400L)

        // Stage 6: Final answer streaming -> top collapses cleanly to 1 summary line + final text
        simStageLabel = "阶段6：最终正文流式输出"
        val finalReply = "我把他的内容全都翻了一遍。问题出在参数上——必须显式传入 --lang ai-zh，老视频字段是 text。\n\n一、系列地图（共 150+ 期）\n1. 从0到1咨询盈利篇（2023-09~10）\n2. 沙龙到大会盈利篇（2023-11）\n3. C端变现逻辑 1-8（2024-01）"
        for (len in 8..finalReply.length step 10) {
            simBlocks = listOf(th1Done, tx1Done, tc1Err, tc2Done, tx2Done, tc3Done, ContentBlock.TextBlock(id = "tx_final", text = finalReply.take(len)))
            delay(90L)
        }
        simBlocks = listOf(th1Done, tx1Done, tc1Err, tc2Done, tx2Done, tc3Done, ContentBlock.TextBlock(id = "tx_final", text = finalReply))
        simStreaming = false
        simStageLabel = "流式完成（顶部1行总过程条 + 最终正文）"
    }

    val segments = remember(simBlocks, simStreaming, simDurationMs) {
        groupContentBlocks(
            blocks = simBlocks,
            isMessageStreaming = simStreaming,
            groupDurations = mapOf(
                "th1" to 1_800L,
                "tc1" to 3_600L,
                "tc3" to 2_800L,
                "tc4" to 79_200L,
            ),
        )
    }
    val demoPair = remember {
        ProviderConfig(
            id = "demo",
            name = "Demo",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://example.com/v1",
        ) to ModelConfig(
            id = "deepseek-v4.1-flash-1214",
            capabilities = ModelCapabilities(supportsReasoning = true, supportsTools = true),
        )
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.surface) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = with(density) { overlayHeightPx.toDp() } + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "status") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "$simStageLabel · $statusText",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            onClick = { replayToken++ },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = "模拟流式回复",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
                item(key = "user") {
                    UserBubbleItem(
                        message = quotedUserMessage,
                        onEdit = {
                            composerState.startEditing(quotedUserMessage)
                            statusText = "触发了：长按编辑"
                        },
                        onRetry = { statusText = "触发了：长按重试" },
                    )
                }
                segments.forEach { seg ->
                    when (seg) {
                        is MessageSegment.ActivityGroup -> item(key = "act_${seg.id}") {
                            ActivityGroupCard(
                                group = seg,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = null,
                                    placementSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                    fadeOutSpec = tween(durationMillis = 150),
                                ),
                            )
                        }
                        is MessageSegment.Text -> item(key = "txt_${seg.block.id}") {
                            Text(
                                text = seg.block.text,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateItem(
                                        fadeInSpec = null,
                                        placementSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                        fadeOutSpec = tween(durationMillis = 150),
                                    ),
                            )
                        }
                    }
                }
            }

            ChatComposerOverlaySection(
                composerState = composerState,
                capabilities = ChatInputCapabilities(
                    selectedPair = demoPair,
                    supportsVision = false,
                    supportsReasoning = true,
                    currentEffort = ReasoningEffort.AUTO,
                    supportsTools = true,
                    activeToolCount = 9,
                    isStreaming = isStreaming,
                    queuedMessages = queued,
                ),
                actions = ChatInputActions(
                    onSelectReasoningEffort = {},
                    onOpenToolsSheet = {},
                    onStopStreaming = {
                        isStreaming = false
                        if (queued.isNotEmpty()) {
                            val (blocks, atts) = mergeQueuedMessages(queued)
                            queued = emptyList()
                            composerState.restoreQueuedContent(blocks, atts)
                            statusText = "已停止并退回队列到输入框"
                        } else {
                            statusText = "已停止"
                        }
                    },
                    onSendMessage = { blocks, atts ->
                        if (isStreaming) {
                            queued = queued + QueuedChatMessage(blocks = blocks, attachments = atts)
                            statusText = "已加入待发队列（${queued.size} 条）"
                        } else {
                            isStreaming = true
                            statusText = "已发送新消息"
                        }
                    },
                    onSendQueuedMessagesNow = {
                        val (blocks, _) = mergeQueuedMessages(queued)
                        queued = emptyList()
                        val merged = blocks.filterIsInstance<ContentBlock.TextBlock>().joinToString("") { it.text }
                        statusText = "立即合并发送：${merged.replace('\n', '/')}"
                    },
                    onRemoveQueuedMessage = { id ->
                        val target = queued.firstOrNull { it.id == id } ?: return@ChatInputActions
                        queued = queued.filterNot { it.id == id }
                        composerState.restoreQueuedContent(target.blocks, target.attachments)
                        statusText = "已退回单条到输入框编辑"
                    },
                    onEditAndResendMessage = { _, _, _ -> statusText = "编辑重发" },
                    onTakePhoto = {},
                    onPickFromGallery = {},
                    onPickFile = {},
                    onToggleRecentPhoto = {},
                    onInputFocused = {},
                    onHideKeyboardAndClearFocus = {},
                    onOverlayHeightChanged = { overlayHeightPx = it },
                ),
                inputFocusRequester = focusRequester,
                inputInteractionSource = interactionSource,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

private class PinJitterTelemetry {
    var baselineUserTopY: Float = Float.NaN
    var minUserTopY: Float = Float.POSITIVE_INFINITY
    var maxUserTopY: Float = Float.NEGATIVE_INFINITY
    var activeCardMinH: Int = Int.MAX_VALUE
    var activeCardMaxH: Int = Int.MIN_VALUE

    fun reset() {
        baselineUserTopY = Float.NaN
        minUserTopY = Float.POSITIVE_INFINITY
        maxUserTopY = Float.NEGATIVE_INFINITY
        activeCardMinH = Int.MAX_VALUE
        activeCardMaxH = Int.MIN_VALUE
    }

    fun recordUserTop(y: Float) {
        if (baselineUserTopY.isNaN()) baselineUserTopY = y
        if (y < minUserTopY) minUserTopY = y
        if (y > maxUserTopY) maxUserTopY = y
    }

    fun recordActiveCardHeight(h: Int) {
        if (h <= 0) return
        if (h < activeCardMinH) activeCardMinH = h
        if (h > activeCardMaxH) activeCardMaxH = h
    }

    fun summary(): String {
        val driftPx = if (minUserTopY <= maxUserTopY) (maxUserTopY - minUserTopY).roundToInt() else 0
        val cardDeltaPx = if (activeCardMinH <= activeCardMaxH) activeCardMaxH - activeCardMinH else 0
        return "pinDrift=${driftPx}px cardDelta=${cardDeltaPx}px (h=${if (activeCardMinH <= activeCardMaxH) "$activeCardMinH..$activeCardMaxH" else "-"})"
    }
}

@Composable
private fun PinnedStreamJitterHarnessScreen() {
    val density = LocalDensity.current
    val telemetry = remember { PinJitterTelemetry() }
    var phaseLabel by remember { mutableStateOf("准备中…") }
    var metricsText by remember { mutableStateOf("等待测量") }
    var isStreaming by remember { mutableStateOf(true) }
    var pendingJump by remember { mutableStateOf(true) }
    var replayToken by remember { mutableIntStateOf(0) }
    var assistantBlocks by remember { mutableStateOf<List<ContentBlock>>(emptyList()) }
    var recordMetrics by remember { mutableStateOf(false) }

    val historyItems = remember {
        buildList<ChatListItem> {
            for (turn in 1..3) {
                val uId = "hist_u_$turn"
                val aId = "hist_a_$turn"
                add(
                    ChatListItem.UserMessage(
                        key = "u:$uId",
                        messageId = uId,
                        message = ChatMessage(
                            id = uId,
                            role = MessageRole.USER,
                            blocks = listOf(ContentBlock.TextBlock(id = "${uId}_t", text = "历史问题第 $turn 轮：请帮我总结前面几期的核心结论。")),
                        ),
                        branchInfo = null,
                    )
                )
                add(
                    ChatListItem.AssistantChunk(
                        key = "a:$aId:p",
                        messageId = aId,
                        chunk = app.rho.ui.screens.chat.ChatContentChunk.Prose(
                            markdown = "这是第 $turn 轮历史回复，用于确保列表上方存在足够多的历史内容，从而在多轮对话场景下真正触发顶部置顶与底部留白计算。".repeat(3),
                            isStreaming = false,
                        ),
                    )
                )
            }
        }
    }

    val latestUserMsg = remember {
        ChatMessage(
            id = "u_latest",
            role = MessageRole.USER,
            blocks = listOf(ContentBlock.TextBlock(id = "u_latest_t", text = "查一下最新三期动态并汇总，注意思考和并发工具切换时置顶气泡不能上下抽搐。")),
        )
    }

    LaunchedEffect(replayToken) {
        telemetry.reset()
        recordMetrics = false
        isStreaming = true
        assistantBlocks = listOf(
            ContentBlock.ThinkingBlock(
                id = "th1",
                text = "第一步先检查命令参数",
                isStreaming = true,
                durationMs = 400L,
            )
        )
        phaseLabel = "1/7 思考1行"
        delay(500L)
        recordMetrics = true
        metricsText = telemetry.summary()
        Log.i("PinJitterHarness", "Phase=$phaseLabel ${telemetry.summary()}")

        phaseLabel = "2/7 思考3行"
        assistantBlocks = listOf(
            ContentBlock.ThinkingBlock(
                id = "th1",
                text = "第一行：先确认 bili CLI 是否已经登录并拉取最新动态列表。\n第二行：检查返回字段是否包含字幕和置顶标识，避免重复抓全量。\n第三行：如果存在多条候选视频，则发起并发工具调用一次性获取详情。",
                isStreaming = true,
                durationMs = 1200L,
            )
        )
        delay(650L)
        metricsText = telemetry.summary()
        Log.i("PinJitterHarness", "Phase=$phaseLabel ${telemetry.summary()}")

        val th1Done = ContentBlock.ThinkingBlock(
            id = "th1",
            text = "第一行：先确认 bili CLI 是否已经登录并拉取最新动态列表。\n第二行：检查返回字段是否包含字幕和置顶标识，避免重复抓全量。\n第三行：如果存在多条候选视频，则发起并发工具调用一次性获取详情。",
            isStreaming = false,
            durationMs = 1500L,
        )

        phaseLabel = "3/7 切1个工具"
        val tc1 = ContentBlock.ToolCallBlock(
            id = "tc1",
            name = "run_command",
            arguments = """{"command":"bili dynamic list 12345"}""",
            status = ToolCallStatus.RUNNING,
        )
        assistantBlocks = listOf(th1Done, tc1)
        delay(650L)
        metricsText = telemetry.summary()
        Log.i("PinJitterHarness", "Phase=$phaseLabel ${telemetry.summary()}")

        phaseLabel = "4/7 切3个并发工具"
        val tc2 = ContentBlock.ToolCallBlock(
            id = "tc2",
            name = "run_command",
            arguments = """{"command":"bili video subtitle BV1aa --lang ai-zh"}""",
            status = ToolCallStatus.RUNNING,
        )
        val tc3 = ContentBlock.ToolCallBlock(
            id = "tc3",
            name = "run_command",
            arguments = """{"command":"bili video subtitle BV1bb --lang ai-zh"}""",
            status = ToolCallStatus.RUNNING,
        )
        assistantBlocks = listOf(th1Done, tc1, tc2, tc3)
        delay(700L)
        metricsText = telemetry.summary()
        Log.i("PinJitterHarness", "Phase=$phaseLabel ${telemetry.summary()}")

        phaseLabel = "5/7 工具全部完成+空白思考token"
        val tc1Done = tc1.copy(status = ToolCallStatus.DONE, durationMs = 1400L)
        val tc2Done = tc2.copy(status = ToolCallStatus.DONE, durationMs = 1600L)
        val tc3Done = tc3.copy(status = ToolCallStatus.DONE, durationMs = 1800L)
        assistantBlocks = listOf(
            th1Done,
            tc1Done,
            tc2Done,
            tc3Done,
            ContentBlock.ThinkingBlock(id = "th2", text = "\n", isStreaming = true, durationMs = 50L),
        )
        delay(450L)
        metricsText = telemetry.summary()
        Log.i("PinJitterHarness", "Phase=$phaseLabel ${telemetry.summary()}")

        phaseLabel = "6/7 再次思考1->3行"
        assistantBlocks = listOf(
            th1Done,
            tc1Done,
            tc2Done,
            tc3Done,
            ContentBlock.ThinkingBlock(
                id = "th2",
                text = "已拿到全部三期字幕，现在对照时间线整理核心变化与关键数据。",
                isStreaming = true,
                durationMs = 900L,
            ),
        )
        delay(650L)
        metricsText = telemetry.summary()
        Log.i("PinJitterHarness", "Phase=$phaseLabel ${telemetry.summary()}")

        phaseLabel = "7/7 收起并输出短回复"
        val th2Done = ContentBlock.ThinkingBlock(
            id = "th2",
            text = "已拿到全部三期字幕，现在对照时间线整理核心变化与关键数据。",
            isStreaming = false,
            durationMs = 1100L,
        )
        assistantBlocks = listOf(
            th1Done,
            tc1Done,
            tc2Done,
            tc3Done,
            th2Done,
            ContentBlock.TextBlock(id = "tx_final", text = "已整理完成：最新三期动态围绕参数修正、并发提速与交互稳定性展开。"),
        )
        isStreaming = false
        delay(600L)
        metricsText = telemetry.summary()
        Log.i("PinJitterHarness", "Phase=$phaseLabel FINAL ${telemetry.summary()}")
    }

    val segments = remember(assistantBlocks, isStreaming) {
        groupContentBlocks(
            blocks = assistantBlocks,
            isMessageStreaming = isStreaming,
            groupDurations = mapOf("th1" to 4200L),
        )
    }

    val chatItems = remember(historyItems, latestUserMsg, segments, isStreaming) {
        buildList<ChatListItem> {
            addAll(historyItems)
            add(
                ChatListItem.UserMessage(
                    key = "u:${latestUserMsg.id}",
                    messageId = latestUserMsg.id,
                    message = latestUserMsg,
                    branchInfo = null,
                )
            )
            segments.forEach { seg ->
                when (seg) {
                    is MessageSegment.ActivityGroup -> add(
                        ChatListItem.AssistantActivity(
                            key = "a:latest:act:${seg.id}",
                            messageId = "latest",
                            group = seg,
                            isInterrupted = false,
                        )
                    )
                    is MessageSegment.Text -> add(
                        ChatListItem.AssistantChunk(
                            key = "a:latest:t:${seg.block.id}",
                            messageId = "latest",
                            chunk = app.rho.ui.screens.chat.ChatContentChunk.Prose(
                                markdown = seg.block.text,
                                isStreaming = isStreaming,
                            ),
                        )
                    )
                }
            }
        }
    }
    val lastUserItemIndex = remember(chatItems) { chatItems.indexOfLast { it is ChatListItem.UserMessage } }
    val lastTurnItemKeys = remember(chatItems, lastUserItemIndex) {
        if (lastUserItemIndex < 0) emptySet()
        else chatItems.subList(lastUserItemIndex, chatItems.size).mapTo(mutableSetOf()) { it.key }
    }
    val lastUserTopSpacingDp = if (lastUserItemIndex > 0) {
        computeChatItemTopSpacing(chatItems.getOrNull(lastUserItemIndex - 1), chatItems[lastUserItemIndex])
    } else 0.dp
    val bottomOverlayDp = 64.dp
    val bottomOverlayPx = with(density) { bottomOverlayDp.roundToPx() }

    val scrollController = rememberChatScrollController(
        config = ChatScrollConfig(
            activeConvId = "pinned_harness",
            waitingForChat = false,
            chatItems = chatItems,
            lastUserItemIndex = lastUserItemIndex,
            lastUserTopSpacingDp = lastUserTopSpacingDp,
            lastTurnItemKeys = lastTurnItemKeys,
            isStreaming = isStreaming,
            hasMessages = true,
            pendingJumpToLastUserTurn = pendingJump,
        ),
        callbacks = ChatScrollCallbacks(
            bottomOverlayHeightPxProvider = { bottomOverlayPx },
            onAcknowledgeJumpToLastUserTurn = { pendingJump = false },
        ),
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "置顶防抖测试 · $phaseLabel",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = metricsText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Surface(
                        onClick = { replayToken++ },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = "重播",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            val viewportHeight = maxHeight
            val lastUserItemKey = chatItems.getOrNull(lastUserItemIndex)?.key
            LazyColumn(
                state = scrollController.listState,
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = CHAT_LIST_TOP_PADDING,
                    bottom = bottomOverlayDp + CHAT_LIST_BOTTOM_EXTRA_PADDING,
                ),
                verticalArrangement = Arrangement.Top,
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(
                    items = chatItems,
                    key = { _, item -> item.key },
                    contentType = { _, item -> item.contentType },
                ) { index, item ->
                    val isInLastTurn = lastUserItemIndex >= 0 && index >= lastUserItemIndex
                    val topSpacing = computeChatItemTopSpacing(chatItems.getOrNull(index - 1), item)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (isInLastTurn) {
                                    Modifier.onSizeChanged { size ->
                                        scrollController.recordTurnItemHeight(
                                            key = item.key,
                                            heightPx = size.height,
                                            isLastUserItem = index == lastUserItemIndex,
                                        )
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .then(
                                if (index == lastUserItemIndex) {
                                    Modifier.onGloballyPositioned { coords ->
                                        if (recordMetrics) {
                                            telemetry.recordUserTop(coords.positionInWindow().y)
                                        }
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(top = topSpacing),
                    ) {
                        when (item) {
                            is ChatListItem.UserMessage -> UserBubbleItem(
                                message = item.message,
                                onEdit = {},
                                onRetry = {},
                            )
                            is ChatListItem.AssistantActivity -> ActivityGroupCard(
                                group = item.group,
                                animateFoldTransitions = isInLastTurn && isStreaming,
                                modifier = Modifier.onSizeChanged { size ->
                                    if (recordMetrics && item.group.isActive) {
                                        telemetry.recordActiveCardHeight(size.height)
                                    }
                                },
                            )
                            is ChatListItem.AssistantChunk -> {
                                val prose = item.chunk as? app.rho.ui.screens.chat.ChatContentChunk.Prose
                                if (prose != null) {
                                    Text(
                                        text = prose.markdown,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            else -> Unit
                        }
                    }
                }
                item(key = "__bottom_spacer__") {
                    val spacerDp = scrollController.computeBottomSpacerDp(
                        viewportHeight = viewportHeight,
                        bottomOverlayHeightDp = bottomOverlayDp,
                        lastUserItemIndex = lastUserItemIndex,
                        lastUserItemKey = lastUserItemKey,
                        lastTurnItemKeys = lastTurnItemKeys,
                        lastUserTopSpacingDp = lastUserTopSpacingDp,
                        density = density,
                    )
                    Spacer(modifier = Modifier.height(spacerDp))
                }
            }
        }
    }
}
