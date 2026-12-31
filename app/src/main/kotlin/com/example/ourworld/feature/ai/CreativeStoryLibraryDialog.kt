package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.IconButton
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// 从多人场景或角色聊天进入时，绑定打开菜单时的副本，避免误读其他副本的剧情。
@Composable
internal fun CopyStoryLibrary(copyId: String, scenesFirst: Boolean = false, onClose: () -> Unit) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var repository by remember(copyId) { mutableStateOf<CreativeRepository?>(null) }
    var failed by remember(copyId) { mutableStateOf(false) }
    LaunchedEffect(copyId) {
        try {
            val store = CreativeStore.get(app)
            val copy = store.copies().first { it.id == copyId }
            repository = CreativeRepository(store, com.example.ourworld.core.data.LocalModelClient(app), copy)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failed = true }
    }
    val ready = repository
    if (ready != null) CreativeStoryLibraryDialog(ready, scope, initialTab = if (scenesFirst) 2 else 1, onClose = onClose)
    else AlertDialog(onDismissRequest = onClose, title = { Text("剧情概要") }, text = {
        if (failed) Text("无法读取此副本") else LinearProgressIndicator(Modifier.fillMaxWidth())
    }, confirmButton = { TextButton(onClick = onClose) { Text("关闭") } })
}

@Composable
internal fun CreativeStoryLibraryDialog(repository: CreativeRepository, scope: CoroutineScope, initialTab: Int = 0, onClose: () -> Unit) {
    val progress by repository.storyGenerating.collectAsState()
    val chapterScroll = rememberLazyListState()
    var chapters by remember(repository) { mutableStateOf<List<StoryChapter>?>(null) }
    var selectedChapter by remember(repository) { mutableStateOf<AiThread?>(null) }
    var tab by remember(repository) { mutableStateOf(initialTab) }
    val changed by repository.plotChanges.collectAsState()
    val overviewChanged by repository.overviewChanges.collectAsState()
    var confirmClear by remember(repository) { mutableStateOf(false) }
    var clearing by remember(repository) { mutableStateOf(false) }
    var plot by remember(repository) { mutableStateOf(PlotVersion(0,0,0,"")) }
    var covered by remember(repository) { mutableStateOf(PlotCoverage()) }
    var full by remember(repository) { mutableStateOf("") }
    var scenes by remember(repository) { mutableStateOf(emptyList<PlotScene>()) }
    var updating by remember(repository) { mutableStateOf(false) }
    var automatic by remember(repository) { mutableStateOf<Boolean?>(null) }
    var savingAuto by remember(repository) { mutableStateOf(false) }
    var settingsError by remember(repository) { mutableStateOf(false) }
    var reload by remember(repository) { mutableStateOf(0) }
    var readError by remember(repository) { mutableStateOf(false) }
    var updateError by remember(repository) { mutableStateOf<String?>(null) }

    // 打开目录只读取保存的概要，生成任务由用户的更新操作或会话切换发起。
    LaunchedEffect(repository, progress, selectedChapter, reload, changed, overviewChanged) {
        try {
            chapters = repository.storyChapters()
            automatic = repository.autoOverview()
            plot = repository.plotState()
            covered = repository.plotCoverage()
            full = repository.plotText()
            scenes = repository.plotScenes()
            readError = false
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            readError = true
        }
    }

    val selected = selectedChapter
    if (selected != null) {
        CreativeStoryOverviewDialog(repository, selected, replying = false, scope = scope, onClose = { selectedChapter = null })
        return
    }

    val entries = chapters.orEmpty()
    val activeChapter = entries.firstOrNull { it.thread.id == progress?.thread }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("剧情概要") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("剧情概要")
                        Text(if (automatic==false) {
                            "已关闭，不生成或发送概要。开启后会开始整理本副本待处理的完整剧情。" +
                                if (repository.online) "使用当前 API，可能产生费用。" else ""
                        } else "生成角色状态和正文时会参考可用的全文及当前会话概要。" +
                            if (repository.online) "每轮写完后用当前 API 整理，可能产生费用。"
                            else "每轮写完后在本机整理。", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = automatic == true, enabled = automatic != null && !savingAuto,
                        modifier = Modifier.testTag("creative.story.auto"),
                        onCheckedChange = { enabled ->
                            savingAuto = true
                            settingsError = false
                            scope.launch {
                                try {
                                    repository.setAutoOverview(enabled, catchUp = true)
                                    automatic = enabled
                                } catch (failure: Exception) {
                                    if (failure is CancellationException) throw failure
                                    settingsError = true
                                } finally {
                                    savingAuto = false
                                }
                            }
                        })
                    IconButton(onClick={confirmClear=true},enabled=!clearing,modifier=Modifier.testTag("creative.plot.clear")) {
                        val tint=MaterialTheme.colorScheme.onSurfaceVariant
                        Canvas(Modifier.size(22.dp).semantics{contentDescription="清空所有概要"}) {
                            val u=size.width/24f
                            fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(tint,Offset(x1*u,y1*u),Offset(x2*u,y2*u),strokeWidth=1.8f*u,cap=StrokeCap.Round)
                            line(4f,6f,20f,6f);line(9f,3f,15f,3f)
                            line(6f,8f,7f,21f);line(18f,8f,17f,21f);line(7f,21f,17f,21f)
                            line(10f,10f,10f,18f);line(14f,10f,14f,18f)
                        }
                    }
                }
                if (settingsError) Text("暂时无法保存概要设置，请重试。", color = MaterialTheme.colorScheme.error)
                if(clearing) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(updateError?.startsWith("暂时无法清空")==true) Text(updateError!!,color=MaterialTheme.colorScheme.error)
                PlotLibraryTabs(tab) { tab = it }
                if(tab!=0 && chapters!=null && !readError) {
                    Text("已整理 ${covered.done} / ${covered.total} 轮完整剧情",style=MaterialTheme.typography.labelMedium)
                    if(updating) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if(!updating && !plot.current) {
                        val notice=covered.issue?.label ?: updateError
                        if(notice!=null) Text(notice+if(covered.done==0) " 暂无已合并轮次；可手动重试。"
                            else " 已完成的部分保留，重试从下一轮继续。",color=MaterialTheme.colorScheme.error)
                    }
                }
                when {
                    readError -> {
                        Text("暂时无法读取剧情概要", color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { reload++ }) { Text("重试") }
                    }
                    chapters == null -> Text("正在读取剧情概要…")
                    tab == 1 -> LazyColumn(Modifier.heightIn(max = 370.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item { Text(when {
                            !plot.current -> "有已完成的剧情待合并"
                            plot.total.isNotBlank() -> "已同步主线和场景的最新剧情"
                            full.isNotBlank() -> "已保存的主线概要"
                            else -> "暂无可整理的剧情"
                        },style=MaterialTheme.typography.labelMedium) }
                        item { PlotSummaryUsage(if(plot.through>0) plot.total else full.removePrefix("原主线已保存概要（跨线路尚未合并）：\n"),
                            STORY_TOTAL_TOKENS,"creative.plot.full.usage") }
                        if(full.isNotBlank()) item { SelectionContainer { Text(full) } }
                    }
                    tab == 2 -> PlotSceneList(scenes)
                    entries.isEmpty() -> Text("暂无章节")
                    else -> LazyColumn(Modifier.heightIn(max = 370.dp), state = chapterScroll) {
                        items(entries, key = { it.thread.id }) { chapter ->
                            TextButton(
                                onClick = { selectedChapter = chapter.thread },
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                            ) {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(chapter.thread.title, style = MaterialTheme.typography.titleSmall)
                                    Text(when {
                                        activeChapter?.thread?.id == chapter.thread.id -> "正在生成概要"
                                        chapter.completedRounds == 0 -> "暂无完整正文"
                                        else -> "已覆盖 ${chapter.coveredRounds} / ${chapter.completedRounds} 轮"
                                    }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    PlotSummaryUsage(chapter.overview, CHAPTER_TOKENS, "creative.plot.chapter.usage")
                                    if (chapter.overview.isNotBlank()) Text(
                                        chapter.overview, style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 6.dp))
                        }
                    }
                }
            }
        },
        dismissButton = {
            if (tab != 0 && !readError && !plot.current && automatic==true) {
                TextButton(enabled = !updating && progress == null, onClick = {
                    updating = true
                    updateError = null
                    scope.launch {
                        try {
                            if (!repository.refreshSharedPlot()) {
                                updateError = "本次未完成合并。"
                            }
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            updateError = "暂时无法更新全文概要"
                        } finally {
                            updating = false
                            reload++
                        }
                    }
                }) { Text(if(covered.issue!=null) "重试未整理部分" else "更新剧情概要") }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("返回") } },
    )
    if(confirmClear) AlertDialog(onDismissRequest={confirmClear=false},
        title={Text("清空所有概要？")},
        text={Text("将清空全部副本已保存的章节、场景、全文和早期概要。原始对话、正文、书稿、角色记忆与状态均保留。之后从新完成的对话开始整理；已关闭的概要不会自动开启。")},
        dismissButton={TextButton(onClick={confirmClear=false}){Text("取消")}},
        confirmButton={TextButton(onClick={
            confirmClear=false;clearing=true
            scope.launch {
                try {
                    repository.clearAllOverviews()
                    updateError=null
                    reload++
                } catch(e:CancellationException){throw e}
                catch(_:Exception){updateError="暂时无法清空概要，请重试。"}
                finally{clearing=false}
            }
        }){Text("清空所有概要")}}
    )
}


@Composable
internal fun PlotLibraryTabs(selected:Int,onSelect:(Int)->Unit) {
    SecondaryTabRow(selectedTabIndex=selected) {
        listOf("章节概要","全文概要","场景概要").forEachIndexed { index,title ->
            Tab(selected=selected==index,onClick={onSelect(index)},text={ Text(title,maxLines=1) })
        }
    }
}

@Composable
internal fun PlotSceneList(scenes:List<PlotScene>) {
    if(scenes.isEmpty()) { Text("暂无场景会话"); return }
    LazyColumn(Modifier.heightIn(max=370.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        items(scenes,key={it.id}) { scene ->
            Column(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text(scene.place+" · "+scene.name,style=MaterialTheme.typography.titleSmall)
                if(scene.pending || scene.text.isBlank()) Text(if(scene.pending) "有已完成的剧情待整理" else "暂无完整剧情",
                    style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                PlotSummaryUsage(scene.text,CHAPTER_TOKENS,"creative.plot.scene.usage")
                if(scene.text.isNotBlank()) SelectionContainer { Text(scene.text) }
            }
            HorizontalDivider()
        }
    }
}
