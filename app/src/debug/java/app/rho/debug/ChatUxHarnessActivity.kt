package app.rho.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.rho.core.model.ContentBlock
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.ThemeMode
import app.rho.core.model.ToolCallStatus
import app.rho.ui.components.ActivityGroupCard
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.groupContentBlocks
import app.rho.ui.screens.chat.ChatComposerOverlaySection
import app.rho.ui.screens.chat.ChatComposerState
import app.rho.ui.screens.chat.ChatInputActions
import app.rho.ui.screens.chat.ChatInputCapabilities
import app.rho.ui.screens.chat.QueuedChatMessage
import app.rho.ui.screens.chat.UserBubbleItem
import app.rho.ui.screens.chat.mergeQueuedMessages
import app.rho.ui.theme.RhoTheme
import kotlinx.coroutines.delay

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

    val quotedUserMessage = remember { buildChatUxQuotedUserMessage() }
    val fullToolOutput = remember { buildChatUxFullToolOutput() }
    var replayToken by remember { mutableIntStateOf(0) }
    var simStreaming by remember { mutableStateOf(false) }
    var simBlocks by remember { mutableStateOf<List<ContentBlock>>(emptyList()) }
    var simDurationMs by remember { mutableLongStateOf(108_000L) }
    var simStageLabel by remember { mutableStateOf("静态已完成态") }

    val staticCompletedBlocks = remember(fullToolOutput) { buildChatUxStaticCompletedBlocks(fullToolOutput) }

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
    val demoPair = remember { buildChatUxDemoPair() }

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
