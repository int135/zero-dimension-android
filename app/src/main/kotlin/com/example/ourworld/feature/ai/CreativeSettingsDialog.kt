package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.state.StateBaseline
import com.example.ourworld.feature.ai.state.StateOwner
import com.example.ourworld.feature.ai.state.StateScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CreativeSettingsDialog(
    repository: CreativeRepository,
    thread: String?,
    onDismiss: () -> Unit,
    memory: Boolean = false,
    embedded: Boolean = false,
    openArchive: Boolean = false,
    readOnly: Boolean = false,
    offstage: Set<String> = emptySet(),
) {
    val scope = rememberCoroutineScope()
    val settingsScroll = rememberLazyListState()
    var generating by remember(repository) { mutableStateOf(false) }
    var notice by remember(repository) { mutableStateOf<String?>(null) }
    var characters by remember(repository) { mutableStateOf<List<CreativeCharacter>?>(null) }
    var playerRole by remember(repository) { mutableStateOf<PlayerRoleCard?>(null) }
    var playerDraft by key(repository.copyId) {
        rememberSaveable(stateSaver = playerRoleDraftSaver) { mutableStateOf<PlayerRoleCard?>(null) }
    }
    var state by remember(repository, thread, readOnly) { mutableStateOf<StateBaseline?>(null) }
    var stateOwner by remember(repository, thread) { mutableStateOf<StateOwner?>(null) }
    var editingFrame by remember(repository) { mutableStateOf(false) }
    var showingReferences by remember(repository, thread) { mutableStateOf(false) }
    var storyTarget by remember(repository, thread) { mutableStateOf<AiThread?>(null) }
    var showingAdvanced by remember(repository, thread) { mutableStateOf(openArchive) }
    var editing by remember(repository) { mutableStateOf<CreativeCharacter?>(null) }
    var deleting by remember(repository) { mutableStateOf(false) }
    var working by remember(repository) { mutableStateOf(false) }
    var refresh by remember(repository) { mutableStateOf(0) }
    var error by remember(repository) { mutableStateOf<String?>(null) }

    // 共用设定与角色卡分别保存，修改任意角色后继续留在当前副本的列表里。
    LaunchedEffect(repository, thread, refresh, readOnly) {
        try {
            characters = repository.chapterCharacters(thread)
            if (!memory) playerRole = repository.playerRole()
            state = if (memory) repository.stateBaseline(thread) else null
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = "暂时无法读取创作设定"
        }
    }

    if (generating) {
        CastGeneratorDialog(repository, onClose = { generating = false }, onImported = { count ->
            generating = false
            notice = "已载入 $count 个角色"
            refresh++
            scope.launch { settingsScroll.scrollToItem(0) }
        })
        if (!embedded) return
    }

    val summary = storyTarget
    if (summary != null) {
        CreativeStoryOverviewDialog(repository, summary, replying = false, scope = scope, onClose = { storyTarget = null })
        return
    }
    if (showingReferences) {
        CreativeReferencesDialog(repository, thread, generating = false,
            onOverview = { id -> storyTarget = AiThread(id, "会话概要") },
            onDismiss = { showingReferences = false },
        )
        return
    }

    val baseline = state
    if (editingFrame && baseline != null) {
        CreativeStateSchemaDialog(
            schema = baseline.schema,
            working = working,
            error = error,
            onClose = { editingFrame = false; error = null },
            onSave = { frame ->
                working = true
                error = null
                scope.launch {
                    try {
                        repository.saveStateSchema(baseline.schema, frame)
                        state = repository.stateBaseline(thread)
                        editingFrame = false
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        error = (failure as? ApiError)?.message ?: "暂时无法保存角色记忆框架"
                    } finally {
                        working = false
                    }
                }
            },
        )
        return
    }

    val player = playerDraft
    if (!memory && player != null) {
        PlayerRoleEditor(card = player, onChange = { playerDraft = it }, working = working, error = error,
            onCancel = { playerDraft = null; error = null },
            onSave = {
                if (!working) {
                    working = true
                    error = null
                    scope.launch {
                        try {
                            repository.savePlayerRole(player)
                            playerRole = player
                            playerDraft = null
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            error = (failure as? ApiError)?.message ?: "暂时无法保存我的设定"
                        } finally {
                            working = false
                        }
                    }
                }
            },
        )
        return
    }

    val character = editing
    var draft by remember(character?.id) { mutableStateOf(character) }
    val owner = stateOwner
    if (owner != null && baseline != null) {
        CreativeStateValuesDialog(baseline, owner, working, error,
            onClose = { stateOwner = null; error = null },
            onGenerate = if (owner.scope == StateScope.Role) ({ repository.draftRoleMemory(thread, owner) }) else null,
            generationNote = if (repository.online) "此操作会用当前 API 整理该角色亲历的片段。" else null,
            interaction = characters?.firstOrNull { it.id == owner.id && owner.scope == StateScope.Role }?.interaction,
            onSave = { edits ->
                working = true
                error = null
                scope.launch {
                    try {
                        repository.saveState(thread, baseline, owner, edits)
                        state = repository.stateBaseline(thread)
                        stateOwner = null
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        error = (failure as? ApiError)?.message ?: "暂时无法保存当前状态"
                    } finally { working = false }
                }
            })
        return
    }

    if (showingAdvanced && baseline != null) {
        CreativeStatePanel(
            state = baseline,
            onEdit = { stateOwner = it; error = null },
            onEditFields = { editingFrame = true; error = null },
            onClose = { if (openArchive) onDismiss() else showingAdvanced = false },
            readOnly = readOnly,
            offstage = offstage,
        )
        return
    }

    if (character != null) {
        if (deleting) {
            AlertDialog(
                onDismissRequest = { if (!working) deleting = false },
                title = { Text("删除「" + character.name + "」？") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("该角色设定将从当前副本移除。")
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                dismissButton = { TextButton(enabled = !working, onClick = { deleting = false }) { Text("取消") } },
                confirmButton = {
                    TextButton(enabled = !working, onClick = {
                        working = true
                        error = null
                        scope.launch {
                            try {
                                repository.deleteCharacter(character.id)
                                characters = characters.orEmpty().filterNot { it.id == character.id }
                                deleting = false
                                editing = null
                                state = null
                                refresh++
                            } catch (failure: Exception) {
                                if (failure is CancellationException) throw failure
                                error = "暂时无法删除角色"
                            } finally {
                                working = false
                            }
                        }
                    }) { Text("确认删除") }
                },
            )
        } else {
            CreativeCharacterEditor(
                character = draft ?: character,
                onChange = { draft = it },
                working = working,
                error = error,
                onCancel = { editing = null; error = null },
                onDelete = { deleting = true; error = null },
                onSave = { name, profile ->
                    working = true
                    error = null
                    scope.launch {
                        try {
                            val saved = repository.saveCharacter(character.id.takeIf(String::isNotEmpty), name, profile)
                            val previous = characters.orEmpty()
                            characters = if (character.id.isEmpty()) previous + saved else previous.map {
                                if (it.id == saved.id) saved else it
                            }
                            editing = null
                            state = null
                            refresh++
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            error = (failure as? ApiError)?.message ?: "暂时无法保存角色设定"
                        } finally {
                            working = false
                        }
                    }
                },
            )
        }
        return
    }

    // 侧栏显示整页列表，聊天入口沿用弹窗，共用角色编辑和批量生成。
    val content: @Composable () -> Unit = {
            LazyColumn(if (embedded) Modifier.fillMaxWidth() else Modifier.heightIn(max = 445.dp), state = settingsScroll, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.let { message -> item {
                    Text(message, color = MaterialTheme.colorScheme.error)
                    TextButton(enabled = !working, onClick = { error = null; refresh++ }) { Text("重试") }
                } }
                if (memory) {
                item {
                    TextButton(enabled = !working, onClick = { showingReferences = true }) { Text("记忆引用") }
                    HorizontalDivider()
                }
                item {
                    if (baseline != null) {
                        TextButton(
                            onClick = { showingAdvanced = true; error = null },
                            enabled = !working,
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            val roles = baseline?.owners?.count { it.scope == StateScope.Role }
                            SettingSummary("角色记忆档案", when (roles) {
                                null -> "正在读取…"
                                0 -> "请先在「角色设定」添加角色"
                                else -> "${roles} 个角色 · 查看、校正和配置状态"
                            })
                        }
                    }
                    HorizontalDivider()
                }
                } else {
                item(key = "player-role-settings") {
                    TextButton(
                        enabled = playerRole != null && !working,
                        onClick = { playerDraft = playerRole; error = null },
                        modifier = Modifier.fillMaxWidth().testTag("creative.player-role"),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        SettingSummary("我", playerRole?.let { card -> card.name.ifBlank { card.identity } }
                            ?.takeIf { it.isNotBlank() }?.let { "玩家主角 · $it" }
                            ?: "玩家主角 · 编辑我在当前副本中的设定")
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.FilledTonalButton(
                            enabled = characters != null && !working, onClick = { notice = null; generating = true },
                            contentPadding = PaddingValues(horizontal = 14.dp),
                        ) { Text("AI 批量生成") }
                        androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                        TextButton(enabled = characters != null && !working, onClick = {
                            editing = CreativeCharacter("", "", "")
                            error = null
                        }) { Text("新增角色") }
                    }
                }
                notice?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.primary) } }
                val entries = characters
                if (entries == null && error == null) item { Text("正在读取角色设定…") }
                if (entries?.isEmpty() == true) item {
                    Text("添加角色后，AI 会根据当前场景判断谁该出场。", style = MaterialTheme.typography.bodyMedium)
                }

                items(entries.orEmpty(), key = { it.id }) { item ->
                    TextButton(
                        enabled = !working,
                        onClick = { editing = item; error = null },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        SettingSummary(item.name, item.profile.ifBlank { "编辑角色设定" })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                }
                }
            }
    }
    if (embedded) content() else AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text(if (memory) "当前会话记忆" else "角色设定") },
        text = content,
        confirmButton = { TextButton(enabled = !working, onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun SettingSummary(title: String, description: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            description,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun CreativeCharacterEditor(
    character: CreativeCharacter,
    onChange: (CreativeCharacter) -> Unit,
    working: Boolean,
    error: String?,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onSave: (String, String) -> Unit,
    preview: Boolean = false,
) {
    val profileLength = remember(character.profile) { characterProfileLength(character.profile) }
    AlertDialog(
        onDismissRequest = { if (!working) onCancel() },
        // 窄屏弹出键盘时收缩可滚动内容，让底部操作留在键盘上方。
        modifier = Modifier.systemBarsPadding().imePadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text(if (preview) "编辑预览" else if (character.id.isEmpty()) "新增角色" else "编辑角色") },
        text = {
            LazyColumn(Modifier.heightIn(max = 335.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    OutlinedTextField(
                        value = character.name,
                        onValueChange = { if (it.length <= CREATIVE_CHARACTER_NAME_LIMIT) onChange(character.copy(name = it)) },
                        label = { Text("角色名称") },
                        singleLine = true,
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    CharacterProfileField(character.profile, { onChange(character.copy(profile = it)) }, profileLength,
                        "角色设定", !working, 2, "身份、性格、人物关系和说话方式")
                }
                error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
            }
        },
        dismissButton = {
            Row {
                if (character.id.isNotEmpty()) {
                    TextButton(enabled = !working, onClick = onDelete) { Text("删除角色") }
                }
                TextButton(enabled = !working, onClick = onCancel) { Text("取消") }
            }
        },
        confirmButton = {
            TextButton(enabled = !working && character.name.isNotBlank() && profileLength <= CREATIVE_CHARACTER_PROFILE_LIMIT,
                onClick = { onSave(character.name, character.profile) }) { Text("保存") }
        },
    )
}

