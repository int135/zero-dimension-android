package com.example.ourworld.feature.ai


import androidx.activity.compose.BackHandler
import com.example.write.LocalWriteDrawerIsOpen
import com.example.write.SaveBeforeDrawerNavigation
import com.example.write.keepContentDrag
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.example.write.writeBodyStyle
import com.example.write.writePageSurfaceColor
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier


import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager


import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ourworld.core.data.ApiError
import com.example.write.R
import com.example.write.localai.LocalModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class RollbackChoice(val thread: String, val target: Long, val tail: Long, val rounds: Int)

private data class PendingTurnEdit(val choice: RollbackChoice, val input: CreativeInput)

@Composable
internal fun AiLayout(
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        // Shared creative pages already have the window-wide gradient underneath them.
        // Standalone editors and modal sheets without that navigation shell keep their own sheet.
        modifier.fillMaxSize().then(if (com.example.write.LocalCreativeNav.current == null)
            Modifier.background(Brush.verticalGradient(listOf(writePageSurfaceColor(), colors.background)))
        else Modifier),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.widthIn(max = 720.dp).fillMaxSize().padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

internal class ChatEditor {
    var thread by mutableStateOf<String?>(null)
    var messages by mutableStateOf(emptyList<AiMessage>())
    var draft by mutableStateOf("")
    var creativeInput by mutableStateOf(CreativeInput())
}

@Composable
internal fun Chat(
    repository: CreativeRepository,
    editor: ChatEditor,
    onBack: () -> Unit,
    manuscript: CreativeChapter?,
    offerDraft: suspend (String) -> Unit,
    saveChapterContinuation: suspend (StoryDraft) -> Unit,
    modifier: Modifier,
    copyName: String,
    onOpenCopies: () -> Unit,
    onNovel: (Long) -> Unit = {},
) {
    var reviewing by remember(repository) { mutableStateOf<AiMessage?>(null) }
    var showSource by remember(repository) { mutableStateOf(false) }
    var editorRetry by remember(repository) { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val scroll = rememberLazyListState()
    val historyScroll = rememberLazyListState()
    var overview by remember(repository) { mutableStateOf<AiOverview?>(null) }
    var thread by editor::thread
    var showUsedPlot by remember(repository,thread) { mutableStateOf(false) }
    var messages by editor::messages
    var draft by editor::draft
    var creativeInput by editor::creativeInput
    var sceneMode by remember(editor) { mutableStateOf(false) }

    fun restoreComposer(saved: LocalAiEditor) {
        val restored = saved.forComposer()
        draft = restored.draft
        creativeInput = restored.creativeInput
        sceneMode = creativeInput.scene.isNotBlank() && creativeInput.dialogue.isBlank()
    }
    var reply by remember(repository) { mutableStateOf("") }
    var error by remember(repository) { mutableStateOf<String?>(null) }
    val diagnostic = remember(repository, editor) { StateJsonSession() }
    DisposableEffect(diagnostic) { onDispose { diagnostic.clear() } }
    LaunchedEffect(diagnostic) {
        repository.overviewChanges.drop(1).collect { diagnostic.clear() }
    }
    var memoryOn by remember(repository) { mutableStateOf<Boolean?>(null) }
    var dormantMemory by remember(repository) { mutableStateOf(false) }
    var showStoryLibrary by remember(repository) { mutableStateOf(false) }
    var editRoles by remember(repository, thread) { mutableStateOf(false) }
    var inspectMemory by remember(repository) { mutableStateOf(false) }
    var inspectTurn by remember(repository) { mutableStateOf(false) }
    var memoryNotice by remember(repository) { mutableStateOf<String?>(null) }
    var recoveryNotice by remember(repository) { mutableStateOf<String?>(null) }
    var request by remember(repository) { mutableStateOf<Job?>(null) }
    var updating by remember(repository) { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var editorReady by remember(editor) { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<AiThread?>(null) }
    var renaming by remember(repository) { mutableStateOf<AiThread?>(null) }
    var renameError by remember(repository) { mutableStateOf<String?>(null) }
    // A preview is not an ordinary draft: leaving the screen must never append it on a later send.
    var pendingEdit by remember(editor, repository, thread) { mutableStateOf<PendingTurnEdit?>(null) }
    var rollbackChoice by remember(repository) { mutableStateOf<RollbackChoice?>(null) }
    var customContinuation by remember(repository) { mutableStateOf(false) }
    var oneLine by rememberSaveable { mutableStateOf(false) }

    fun showError(failure: Exception) {
        if (failure is CancellationException) throw failure
        error = aiError(failure)
    }

    suspend fun refresh() {
        try {
            overview = repository.overview()
        } catch (failure: Exception) {
            showError(failure)
        }
    }
    LaunchedEffect(editor, editorRetry) {
        try {
            val saved = repository.editor()
            if (thread != saved.thread) diagnostic.clear()
            messages = saved.thread?.let { repository.history(it) }.orEmpty()
            thread = saved.thread
            restoreComposer(saved)
            editorReady = true
        } catch (failure: Exception) {
            // Never auto-save a blank editor over a draft that failed to load.
            showError(failure)
        }
    }
    LaunchedEffect(repository) { LocalModels.changes.collect { refresh() } }
    LaunchedEffect(repository, editorReady, thread, draft, creativeInput, request != null) {
        // 本机聊天保存当前编辑位置和草稿，创作草稿归当前副本。
        if (editorReady && request == null) {
            try {
                repository.saveEditor(LocalAiEditor(thread, draft, creativeInput))
            } catch (failure: Exception) {
                showError(failure)
            }
        }
    }
    // 流式回复转为已保存消息时，列表测量和滚动必须基于同一帧的消息与临时气泡。
    val visibleMessages = messages
    val streamingText = reply
    LaunchedEffect(visibleMessages.size, streamingText) {
        val last = visibleMessages.lastIndex + if (streamingText.isNotEmpty()) 1 else 0
        if (last >= 0) scroll.scrollToItem(last)
    }

    fun reset() {
        pendingEdit = null
        diagnostic.clear()
        thread = null
        messages = emptyList()
        draft = ""
        creativeInput = creativeInput.clearFields()
        sceneMode = false
        error = null
        memoryNotice = null
    }

    // Do not start expensive device inference when browsing the history.
    // The send path checks the current preceding summaries before composing any reply.
    fun startNewThread() = reset()

    fun openThread(item: AiThread) {
        diagnostic.clear()
        updating = true
        error = null
        scope.launch {
            try {
                messages = repository.history(item.id)
                pendingEdit = null
                thread = item.id
                draft = ""
                creativeInput = creativeInput.clearFields()
                sceneMode = false
                memoryNotice = null
                history = false
            } catch (failure: Exception) {
                showError(failure)
            } finally {
                updating = false
            }
        }
    }

    val hasQuestion = creativeInput.hasText
    val displayedEdit = pendingEdit
    val displayedInput = displayedEdit?.input ?: creativeInput

    fun send(continuationWords: Int? = null) {
        val edit = pendingEdit
        val activeInput = edit?.input ?: creativeInput
        if (request != null || updating || (edit != null && continuationWords != null) ||
            (!activeInput.hasText && continuationWords == null)) return
        val continuing = continuationWords != null
        // 快捷续写不带草稿。普通发送按内容分配说话人，不依赖当前显示哪一项。
        val structuredInput = if (continuing) null else activeInput.turn()
        val question = if (continuationWords != null) continuationPrompt(continuationWords)
            else checkNotNull(structuredInput).message()

        val ordinaryEditor = LocalAiEditor(thread, draft, creativeInput)
        val previousEditor = ordinaryEditor.copy(creativeInput = activeInput)
        val diagnosticRequest = diagnostic.begin()
        val diagnosticOverviewVersion = repository.overviewChanges.value
        focus.clearFocus()
        var previous = messages
        val outgoing = AiMessage("user", question, splitInput = structuredInput?.split == true)
        if (edit == null) {
            messages = previous + outgoing
            if (!continuing) creativeInput = creativeInput.clearFields()
        }
        error = null
        memoryNotice = null
        request = scope.launch {
            var accepted = false
            var complete = false
            var stateProblem: String? = null
            try {
                if (edit == null) {
                    repository.saveEditor(previousEditor)
                } else {
                    // Only an explicit send commits. A stale tail or an invalid draft must leave history intact.
                    val choice = edit.choice
                    withContext(NonCancellable) {
                        repository.resendEditedTurn(choice.thread, choice.target, choice.tail, ordinaryEditor, activeInput)
                        previous = previous.takeWhile { it.id != choice.target }
                        pendingEdit = null
                        messages = previous + outgoing
                        creativeInput = creativeInput.clearFields()
                    }
                }
                val response = repository.ask(question, thread, structuredInput, keepDraft = continuing,
                    onStateDiagnostic = { result ->
                        if (repository.overviewChanges.value == diagnosticOverviewVersion)
                            diagnostic.record(diagnosticRequest, result)
                    }) { stateProblem = it }
                response.takeWhile { event ->
                    if (event.has("error")) throw ApiError(502, event.getString("error"))
                    event.optString("threadId").takeIf(String::isNotEmpty)?.let {
                        accepted = true
                        thread = it
                    }
                    reply += event.optString("delta")
                    if (event.has("recoveryNotice")) recoveryNotice = event.getString("recoveryNotice").ifBlank { null }

                    else if (event.has("memoryNotice")) memoryNotice = event.optString("memoryNotice")
                    complete = event.optBoolean("done")
                    !complete
                }.collect {}
                if (!complete) error = "回复中断，请稍后重试"
                else if (reply.isEmpty()) error = "模型没有返回文字回复"
            } catch (failure: Exception) {
                showError(failure)
            } finally {
                // 会话接收后回到「我说」，未接收则恢复两份原稿和当前输入位置。
                if (accepted) {
                    if (!continuing) sceneMode = false
                    val stored = withContext(NonCancellable) {
                        try {
                            thread?.let { repository.history(it) }
                        } catch (failure: Exception) {
                            showError(failure)
                            null
                        }
                    }
                    if (stored != null) messages = stored
                    else if (reply.isNotEmpty()) messages = messages + AiMessage("assistant", reply, stateProblem, complete = complete)
                } else {
                    messages = previous
                    if (edit == null || pendingEdit == null) {
                        // After a committed rewind, a failed request retries as an ordinary draft.
                        draft = previousEditor.draft
                        creativeInput = previousEditor.creativeInput
                    }
                }
                reply = ""
                recoveryNotice = null
                request = null
            }
        }
    }

    fun chooseRollback(message: AiMessage): RollbackChoice? {
        val activeThread = thread ?: return null
        // 长按回复时，以它绑定的用户输入为回滚起点。
        val target = (if (message.role == "user") message.id else message.inputId) ?: return null
        val tail = messages.lastOrNull()?.id ?: return null
        val rounds = messages.count { it.role == "user" && (it.id ?: 0) >= target }
        return RollbackChoice(activeThread, target, tail, rounds)
    }

    fun editLastInput(message: AiMessage) {
        if (request != null || updating || hasQuestion || pendingEdit != null) return
        val choice = chooseRollback(message) ?: return
        val split = message.splitInput ?: isSplitCreativeMessage(message.text)
        if (!split && draft.isNotBlank()) {
            error = "请先处理原输入模式里的草稿，再编辑这轮"
            return
        }
        val input = if (split) restoreCreativeInput(message.text)
            else CreativeInput(split = true, dialogue = message.text)
        pendingEdit = PendingTurnEdit(choice, input)
        sceneMode = input.scene.isNotBlank() && input.dialogue.isBlank()
        error = null
    }

    fun cancelTurnEdit() {
        if (request != null || updating) return
        pendingEdit = null // Both temporary fields and the rewind target are discarded together.
        sceneMode = false
        error = null
        focus.clearFocus()
    }

    fun rollback(choice: RollbackChoice) {
        val source = repository
        if (thread != choice.thread || request != null || updating || hasQuestion || pendingEdit != null) return
        diagnostic.clear()
        focus.clearFocus()
        error = null
        rollbackChoice = null
        updating = true
        scope.launch {
            val rebuilding = "正在重写剧情记忆…"
            try {
                // 回滚是本地编辑操作，只有离线模式可以立即重写概要。
                val restored = source.rollback(choice.thread, choice.target, choice.tail,
                    LocalAiEditor(choice.thread, draft, creativeInput))
                messages = messages.takeWhile { it.id != choice.target }
                restoreComposer(restored)
                if (source.online || !source.autoOverview()) {
                    memoryNotice = "已在本机回滚。剧情概要待更新，可在概要中手动整理。"
                    return@launch
                }
                memoryNotice = rebuilding
            } catch (failure: Exception) {
                showError(failure)
                return@launch
            } finally {
                updating = false
            }
            val rewritten = try {
                source.refreshStory(choice.thread)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                false
            }
            if (thread == choice.thread && memoryNotice == rebuilding) {
                memoryNotice = if (rewritten) "本会话概要已重写" else "本会话概要待更新，可在概要中重试"
            }
        }
    }

    fun leaveEditor(action: () -> Unit) {
        // 在返回（含系统返回）及切换副本前，先等生成收尾，再保存还原后的输入。
        if (updating) return
        diagnostic.clear()
        if (!editorReady) {
            action()
            return
        }
        focus.clearFocus()
        updating = true
        scope.launch {
            try {
                request?.cancelAndJoin()
                repository.saveEditor(LocalAiEditor(thread, draft, creativeInput))
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "本机草稿暂时无法保存"
            } finally {
                updating = false
            }
        }
    }

    SaveBeforeDrawerNavigation(::leaveEditor)
    BackHandler(enabled = !LocalWriteDrawerIsOpen.current) { leaveEditor(onBack) }
    val canUseActions = editorReady && request == null && !updating
    LaunchedEffect(repository, canUseActions) {
        if (canUseActions) try {
            val enabled = repository.stateEnabled()
            dormantMemory = !enabled && repository.hasDormantMemory()
            memoryOn = enabled
            if (!enabled) diagnostic.clear()
        } catch (failure: Exception) { showError(failure) }
    }
    // 复用当前副本的角色编辑器，关闭后继续原会话并保留草稿。
    if (showStoryLibrary) CreativeStoryLibraryDialog(repository, scope) { showStoryLibrary = false }
    if (editRoles) CreativeSettingsDialog(repository, thread, onDismiss = { editRoles = false })
    val canInspectTurn = memoryOn == true && request != null && diagnostic.latest?.accepted == true && !updating
    if (inspectMemory) CreativeSettingsDialog(repository, thread, onDismiss = { inspectMemory = false },
        memory = true, openArchive = inspectTurn, readOnly = request != null,
        offstage = diagnostic.latest?.takeIf { it.accepted }?.offstage.orEmpty())
    val completedInputs = remember(messages) { messages.filter { it.role == "assistant" && it.complete }
        .mapNotNull { it.inputId }.toSet() }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val nav = com.example.write.LocalCreativeNav.current
        // 和多人场景对齐，切副本前仍通过 leaveEditor 保存当前输入。
        val copyAction: @Composable () -> Unit = {
            AiToolButton(R.drawable.ic_creative_copies, "选择或编辑副本：$copyName", canUseActions,
                onClick = { leaveEditor(onOpenCopies) }, modifier = Modifier.testTag("creative.pick-copy"))
        }
        if (nav != null) com.example.write.CreativeTabs(nav, enabled = !updating, trailing = copyAction)
        else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !updating, onClick = { leaveEditor(onBack) }) { Text("返回") }
            Spacer(Modifier.weight(1f))
            copyAction()
        }
        if (!editorReady && error != null) {
            TextButton(onClick = { error = null; editorRetry++ }) { Text("重新读取草稿") }
        }
        if (manuscript != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { focus.clearFocus(); showSource = true },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(manuscript.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val lastAnswer = messages.lastOrNull { it.role == "assistant" && it.text.isNotBlank() }
                if (lastAnswer != null) {
                    TextButton(enabled = canUseActions, onClick = { reviewing = lastAnswer }) { Text("送至草稿") }
                }
            }
        }
        LazyColumn(
            state = scroll,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(visibleMessages) { message ->
                val cutoff = message.id?.takeIf { message.complete && canUseActions &&
                    if (message.role == "user") it in completedInputs else message.inputId != null }
                ChatMessage(
                    message,
                    interactive = true,
                    showCreativeSplit = true,
                    onDraft = if (manuscript != null && message.role == "assistant" && canUseActions) {
                        { excerpt -> reviewing = message.copy(text = excerpt) }
                    } else null,
                    onRollback = if ((if (message.role == "user") message.id else message.inputId) != null) {
                        { rollbackChoice = chooseRollback(message) }
                    } else null,
                    rollbackEnabled = canUseActions && !hasQuestion && pendingEdit == null,
                    onNovel = cutoff?.let { id -> { focus.clearFocus(); onNovel(id) } },
                )
            }
            if (streamingText.isNotEmpty()) item { ChatMessage(AiMessage("assistant", streamingText)) }
        }
        error?.let { problem ->
            if (diagnostic.latest != null && request == null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(problem, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                    AiToolButton(R.drawable.ic_state_json, "查看本轮状态 JSON", canUseActions,
                        onClick = diagnostic::show, modifier = Modifier.testTag("creative.state-json-error"))
                }
            } else Text(problem, color = MaterialTheme.colorScheme.error)
        }
        val phase = recoveryNotice
        (phase ?: memoryNotice)?.let { notice ->
            var seconds by remember(phase) { mutableStateOf(0L) }
            LaunchedEffect(phase) {
                if (phase != null) {
                    val started = android.os.SystemClock.elapsedRealtime()
                    while (true) {
                        delay(1_000)
                        seconds = (android.os.SystemClock.elapsedRealtime() - started) / 1_000
                    }
                }
            }
            Text(if (seconds > 0) "$notice 已等待 $seconds 秒" else notice,
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val lastUser = messages.lastOrNull { it.role == "user" && it.id != null }
        if (lastUser != null && request == null) {
            TextButton(enabled = canUseActions && (pendingEdit != null || !hasQuestion), onClick = {
                if (pendingEdit != null) cancelTurnEdit() else editLastInput(lastUser)
            }) { Text(if (pendingEdit != null) "取消编辑" else "撤回并编辑") }
        }
        if (request != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        // 仅旧版同时保存两套独立草稿时出现，需明确载入后才能发送旧普通稿。
        if (draft.isNotBlank()) {
            TextButton(enabled = canUseActions && !hasQuestion && pendingEdit == null, onClick = {
                restoreComposer(LocalAiEditor(thread, draft))
            }) { Text(if (hasQuestion) "另有旧版普通草稿，本次不发送" else "载入旧版普通草稿") }
        }
        // 工具栏紧贴输入框，键盘弹出时与输入区一起上移。
        BoxWithConstraints(Modifier.fillMaxWidth().keepContentDrag()) {
            val compact = maxWidth < 240.dp
            val tools = if (compact) Modifier.horizontalScroll(rememberScrollState()) else Modifier.fillMaxWidth()
            Row(tools.testTag("creative.composer-tools"), verticalAlignment = Alignment.CenterVertically) {
                AiToolButton(R.drawable.ic_ai_new_chat, "新对话", canUseActions, ::startNewThread)
                AiToolButton(R.drawable.ic_ai_history, "历史对话", canUseActions, onClick = {
                    history = true
                    updating = true
                    scope.launch {
                        try {
                            refresh()
                        } finally {
                            updating = false
                        }
                    }
                })
                com.example.write.RoleMemoryTool(memoryOn, canUseActions || canInspectTurn, "creative.role-memory",
                    "主线当前副本", onInspect = { inspectTurn = canInspectTurn; inspectMemory = true },
                    dormant = dormantMemory, inspectOnly = canInspectTurn) { enabled ->
                    diagnostic.clear()
                    updating = true
                    error = null
                    scope.launch {
                        try {
                            repository.setStateEnabled(enabled, resetPrevious = dormantMemory)
                            dormantMemory = false
                            memoryOn = enabled
                            memoryNotice = when {
                                !enabled -> "已关闭并清空本副本的角色记忆"
                                repository.characters().isEmpty() -> "角色记忆已开启，请从「…」菜单进入「角色设定」添加角色"
                                else -> "角色记忆已开启，从下一轮开始更新"
                            }
                        } catch (failure: Exception) { showError(failure) }
                        finally { updating = false }
                    }
                }
                CreativeMoreMenu(
                    enabled = canUseActions,
                    canContinue = canUseActions && overview?.ready == true && pendingEdit == null,
                    canStartOneLine = pendingEdit == null,
                    onOneLine = { focus.clearFocus(); oneLine = true },
                    onContinue = { send(DEFAULT_CONTINUATION_WORDS) },
                    onCustomize = { focus.clearFocus(); customContinuation = true },
                    onRoles = { focus.clearFocus(); editRoles = true },
                    onStory = { focus.clearFocus(); showStoryLibrary = true },
                    onStateJson = if (diagnostic.latest != null) diagnostic::show else null,
                )
                if(!compact) Spacer(Modifier.weight(1f))
                AiToolButton(R.drawable.ic_plot_quote,"参考概要",canUseActions,onClick={focus.clearFocus();showUsedPlot=true},
                    modifier=Modifier.testTag("creative.plot-reference"))
            }
        }
        CreativeComposer(
            input = displayedInput, sceneMode = sceneMode, editable = canUseActions,
            onSwitch = { sceneMode = !sceneMode },
            ready = overview?.ready == true, generating = request != null,
            onChange = { changed ->
                val edit = pendingEdit
                // An IME may finish composing on focus loss; never route an old edit into the ordinary draft.
                if (edit?.choice === displayedEdit?.choice && request == null && !updating) {
                    if (edit != null) pendingEdit = edit.copy(input = changed) else creativeInput = changed
                }
            }, onSend = { send() },
            onStop = { error = "已停止生成"; request?.cancel() },
        )
    }

    if (diagnostic.opened) diagnostic.latest?.let { StateJsonDialog(it, diagnostic::close) }

    if(showUsedPlot) {
        val reset by repository.overviewChanges.collectAsState()
        var reference by remember(repository,thread){mutableStateOf<PlotReference?>(null)}
        var loading by remember(repository,thread){mutableStateOf(true)}
        var failed by remember(repository,thread){mutableStateOf(false)}
        LaunchedEffect(repository,thread,reset) {
            loading=true;reference=null
            try { reference=thread?.let { repository.usedPlot(it) } }
            catch(e:CancellationException){throw e}
            catch(_:Exception){failed=true}
            finally {loading=false}
        }
        PlotReferenceDialog(reference, loading, failed, onOverview = { showStoryLibrary = true }) {
            showUsedPlot = false
        }
    }

    if (showSource && manuscript != null) {
        AlertDialog(
            onDismissRequest = { showSource = false },
            title = { Text("本次书稿参考") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("按篇幅选取节选，优先保留正文末尾。未采纳的草稿和后续章节不会自动带入。")
                    Text(manuscript.context(), style = writeBodyStyle(MaterialTheme.typography.bodyMedium))
                }
            },
            confirmButton = { TextButton(onClick = { showSource = false }) { Text("知道了") } },
        )
    }
    if (manuscript != null) reviewing?.let { candidate ->
        AlertDialog(
            onDismissRequest = { if (!updating) reviewing = null },
            title = { Text("送至章节草稿？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(manuscript.title, style = MaterialTheme.typography.titleSmall)
                    Text("回到编辑器后再决定是否插入，不会修改现有正文。")
                    if (!candidate.complete) Text("这段生成曾中断，仅保留了部分正文。", color = MaterialTheme.colorScheme.error)
                    Text(candidate.text, style = writeBodyStyle(MaterialTheme.typography.bodyMedium))
                }
            },
            dismissButton = { TextButton(enabled = !updating, onClick = { reviewing = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = canUseActions, onClick = {
                    updating = true
                    error = null
                    scope.launch {
                        try {
                            offerDraft(candidate.text)
                            memoryNotice = "已送至章节草稿，返回编辑器即可预览。"
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            error = "暂时无法添加章节草稿，对话仍保留在本机。"
                        } finally {
                            reviewing = null
                            updating = false
                        }
                    }
                }) { Text("送至草稿") }
            },
        )
    }

    if (oneLine) {
        OneLineDialog(
            online = repository.online,
            ready = overview?.ready == true,
            toChapter = manuscript != null,
            load = { repository.oneLineDraft(thread) },
            checkpoint = { story -> repository.checkpointStory(thread, story) },
            clear = { legacy -> repository.clearStory(thread, legacy) },
            source = { direction -> repository.continuationSource(thread, direction) },
            validate = { story -> repository.checkContinuation(story, thread) },
            prepare = { story, words -> repository.planContinuation(thread, story, words) },
            generate = { turn ->
                diagnostic.clear()
                repository.generateStoryTurn(turn)
            },
            save = { story ->
                if (manuscript != null) {
                    repository.checkContinuation(story, thread)
                    saveChapterContinuation(story)
                } else {
                    val adopted = repository.acceptChatContinuation(story, thread)
                    diagnostic.clear()
                    // The insert is already committed; a refresh failure must not prompt a duplicate adoption.
                    thread = adopted
                    try {
                        messages = repository.history(adopted)
                        refresh()
                    } catch (failure: Exception) {
                        showError(failure)
                    }
                    scope.launch {
                        if (repository.autoOverview()) {
                            recoveryNotice = "正在更新本会话剧情概要…"
                            try {
                                if (repository.autoRefreshOverview(adopted) == false)
                                    memoryNotice = "剧情概要暂未更新，完整正文已保留。"
                            } catch (failure: Exception) {
                                if (failure is CancellationException) throw failure
                                memoryNotice = "剧情概要暂未更新，完整正文已保留。"
                            } finally {
                                recoveryNotice = null
                            }
                        }
                    }
                }
            },
            onClose = { notice ->
                oneLine = false
                if (notice != null) memoryNotice = notice
            },
        )
    }
    if (customContinuation) {
        CreativeContinuationDialog(onClose = { customContinuation = false }, onContinue = { length ->
            customContinuation = false
            send(length)
        })
    }
    rollbackChoice?.let { choice ->
        AlertDialog(
            onDismissRequest = { rollbackChoice = null },
            title = { Text("回滚到选中的对话？") },
            text = {
                val memory = if (repository.online) "。本次不调用 API，剧情概要可稍后手动更新" else "并重写剧情记忆"
                Text("将移除本会话从此处起的 ${choice.rounds} 轮，恢复选中轮的输入$memory。后续会话的正文会保留。")
            },
            dismissButton = { TextButton(onClick = { rollbackChoice = null }) { Text("取消") } },
            confirmButton = { TextButton(onClick = { rollback(choice) }) { Text("确认回滚") } },
        )
    }

    if (history && deleting == null && renaming == null) {
        AlertDialog(
            onDismissRequest = { if (!updating) history = false },
            title = {
                val chapters = com.example.write.LocalCreativeNav.current?.chapters
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("创作目录", Modifier.weight(1f))
                    if (chapters != null) TextButton(enabled = !updating, onClick = { history = false; chapters() }) {
                        Text("已成章")
                    }
                }
            },
            text = {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 375.dp),
                    state = historyScroll,
                ) {
                    if (updating) item { Text("正在加载…") }
                    else if (overview?.threads.isNullOrEmpty()) item { Text("暂无历史对话") }
                    error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
                    items(overview?.threads.orEmpty(), key = { it.id }) { item ->
                        CreativeChapterRow(
                            title = item.title,
                            enabled = !updating,
                            onOpen = { openThread(item) },
                            onRename = { renaming = item; renameError = null },
                            onDelete = { deleting = item },
                        )
                    }
                }
            },
            confirmButton = { TextButton(enabled = !updating, onClick = { history = false }) { Text("关闭") } },
        )
    }
    renaming?.let { item ->
        RenameCreativeChapterDialog(
            chapter = item,
            busy = updating,
            error = renameError,
            onClose = { renaming = null },
            onSave = { input ->
                updating = true
                renameError = null
                scope.launch {
                    try {
                        // 按 ID 更新目录标题，当前会话、草稿和列表位置继续保留。
                        val title = repository.renameThread(item.id, input)
                        overview = overview?.let { data ->
                            data.copy(threads = data.threads.map { if (it.id == item.id) it.copy(title = title) else it })
                        }
                        renaming = null
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        renameError = (failure as? ApiError)?.message ?: "暂时无法保存对话名称，请重试"
                    } finally {
                        updating = false
                    }
                }
            },
        )
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { if (!updating) deleting = null },
            title = { Text("删除对话？") },
            text = { Text(item.title) },
            dismissButton = { TextButton(enabled = !updating, onClick = { deleting = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !updating, onClick = {
                    updating = true
                    error = null
                    scope.launch {
                        try {
                            repository.delete(item.id)
                            diagnostic.clear()
                            overview = overview?.let { it.copy(threads = it.threads.filterNot { entry -> entry.id == item.id }) }
                            if (thread == item.id) reset()
                            deleting = null
                        } catch (failure: Exception) {
                            deleting = null
                            showError(failure)
                        } finally {
                            updating = false
                        }
                    }
                }) { Text("确认删除") }
            },
        )
    }
}

internal fun aiError(failure: Exception) =
    if (failure is ApiError) failure.message.orEmpty() else "本机操作未完成，请重试"
