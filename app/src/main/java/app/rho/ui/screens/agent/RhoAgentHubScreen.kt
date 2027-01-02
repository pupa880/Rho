package app.rho.ui.screens.agent

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import app.rho.ui.icons.RhoIcons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import app.rho.core.model.AgentMemorySnapshot
import app.rho.core.model.DailyMemoryLogEntry
import app.rho.ui.components.UnsavedChangesDialog
import app.rho.ui.motion.RhoTabContent
import app.rho.ui.motion.rememberOverlayTransitionSettled
import kotlinx.coroutines.launch

private enum class AgentHubTab(val title: String) {
    MEMORY("记忆"),
    TASKS("定时任务"),
    SETTINGS("运行设置"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RhoAgentHubScreen(
    state: RhoAgentHubUiState,
    actions: RhoAgentHubActions,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var selectedTab by remember { mutableIntStateOf(0) }
    var memoryLoading by remember { mutableStateOf(true) }
    var loadedUserProfile by remember { mutableStateOf("") }
    var loadedLongTermMemory by remember { mutableStateOf("") }
    var draftUserProfile by remember { mutableStateOf("") }
    var draftLongTermMemory by remember { mutableStateOf("") }
    var dailyLogs by remember { mutableStateOf<List<DailyMemoryLogEntry>>(emptyList()) }
    var isSavingMemory by remember { mutableStateOf(false) }
    var showUnsavedDialog by remember { mutableStateOf(false) }

    val isMemoryDirty = !memoryLoading && (
        draftUserProfile != loadedUserProfile || draftLongTermMemory != loadedLongTermMemory
    )

    suspend fun reloadMemory() {
        memoryLoading = true
        val snap: AgentMemorySnapshot = actions.onLoadMemory()
        loadedUserProfile = snap.userProfile.trimEnd()
        loadedLongTermMemory = snap.longTermMemory.trimEnd()
        draftUserProfile = loadedUserProfile
        draftLongTermMemory = loadedLongTermMemory
        dailyLogs = snap.dailyLogs
        memoryLoading = false
    }

    val transitionSettled = rememberOverlayTransitionSettled()
    var hasLoadedMemory by remember { mutableStateOf(false) }

    LaunchedEffect(transitionSettled) {
        if (!transitionSettled || hasLoadedMemory) return@LaunchedEffect
        hasLoadedMemory = true
        reloadMemory()
    }

    // Reload memory files automatically when compaction finishes so user immediately sees updates.
    var prevCompacting by remember { mutableStateOf(state.isCompacting) }
    LaunchedEffect(state.isCompacting) {
        if (prevCompacting && !state.isCompacting && !isMemoryDirty) {
            reloadMemory()
        }
        prevCompacting = state.isCompacting
    }

    fun saveCoreMemory(exitAfterSave: Boolean = false) {
        if (isSavingMemory) return
        scope.launch {
            isSavingMemory = true
            try {
                actions.onSaveCoreMemory(draftUserProfile, draftLongTermMemory)
                val snap = actions.onLoadMemory()
                loadedUserProfile = snap.userProfile.trimEnd()
                loadedLongTermMemory = snap.longTermMemory.trimEnd()
                draftUserProfile = loadedUserProfile
                draftLongTermMemory = loadedLongTermMemory
                dailyLogs = snap.dailyLogs
                if (exitAfterSave) {
                    actions.onBack()
                } else {
                    snackbarHostState.showSnackbar("已保存记忆文件")
                }
            } finally {
                isSavingMemory = false
            }
        }
    }

    fun requestBack() {
        if (isMemoryDirty) showUnsavedDialog = true else actions.onBack()
    }

    BackHandler(enabled = isMemoryDirty) {
        showUnsavedDialog = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("rho agent 管理") },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
                        Icon(RhoIcons.Back, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                AgentHubTab.entries.forEachIndexed { idx, tab ->
                    val label = if (tab == AgentHubTab.TASKS && state.tasks.isNotEmpty()) {
                        "${tab.title} ${state.tasks.count { it.enabled }}/${state.tasks.size}"
                    } else {
                        tab.title
                    }
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = {
                            Text(
                                text = label,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            RhoTabContent(
                targetState = AgentHubTab.entries[selectedTab],
                label = "rho_agent_hub_tab",
                modifier = Modifier.weight(1f),
            ) { tab ->
                when (tab) {
                    AgentHubTab.MEMORY -> AgentMemoryTab(
                        innerBottomPadding = innerPadding.calculateBottomPadding(),
                        state = AgentMemoryUiState(
                            loading = memoryLoading,
                            userProfile = draftUserProfile,
                            longTermMemory = draftLongTermMemory,
                            dailyLogs = dailyLogs,
                            isDirty = isMemoryDirty,
                            isSaving = isSavingMemory,
                            uncompactedMessageCount = state.uncompactedMessageCount,
                            latestContextTokens = state.latestContextTokens,
                            effectiveSuggestTokens = state.effectiveSuggestTokens,
                            isCompacting = state.isCompacting,
                        ),
                        actions = AgentMemoryActions(
                            onUserProfileChange = { draftUserProfile = it },
                            onLongTermMemoryChange = { draftLongTermMemory = it },
                            onSaveMemory = { saveCoreMemory(exitAfterSave = false) },
                            onResetDraft = {
                                draftUserProfile = loadedUserProfile
                                draftLongTermMemory = loadedLongTermMemory
                            },
                            onCompactNow = actions.onCompactNow,
                            onFoldContextOnly = actions.onFoldContextOnly,
                            onReadDailyLog = actions.onReadDailyLog,
                            onDeleteDailyLog = { fileName ->
                                scope.launch {
                                    val deleted = actions.onDeleteDailyLog(fileName)
                                    if (deleted) {
                                        dailyLogs = dailyLogs.filterNot { it.fileName == fileName }
                                        snackbarHostState.showSnackbar("已删除日志 $fileName")
                                    }
                                }
                            },
                        ),
                    )

                    AgentHubTab.TASKS -> AgentTasksTab(
                        innerBottomPadding = innerPadding.calculateBottomPadding(),
                        tasks = state.tasks,
                        runLogs = state.runLogs,
                        runningTaskIds = state.runningTaskIds,
                        onSaveTask = { task ->
                            actions.onSaveTask(task)
                            scope.launch { snackbarHostState.showSnackbar("已保存任务「${task.name}」") }
                        },
                        onToggleTask = actions.onToggleTask,
                        onDeleteTask = { id ->
                            actions.onDeleteTask(id)
                            scope.launch { snackbarHostState.showSnackbar("已删除任务") }
                        },
                        onRunTaskNow = actions.onRunTaskNow,
                    )

                    AgentHubTab.SETTINGS -> AgentSettingsTab(
                        innerBottomPadding = innerPadding.calculateBottomPadding(),
                        state = state,
                        actions = actions,
                    )
                }
            }
        }
    }

    if (showUnsavedDialog) {
        UnsavedChangesDialog(
            message = "记忆文件有尚未保存的更改，离开前是否保存？",
            canSave = !isSavingMemory,
            onSaveAndExit = {
                showUnsavedDialog = false
                saveCoreMemory(exitAfterSave = true)
            },
            onDiscardAndExit = {
                showUnsavedDialog = false
                actions.onBack()
            },
            onDismiss = { showUnsavedDialog = false },
        )
    }
}
