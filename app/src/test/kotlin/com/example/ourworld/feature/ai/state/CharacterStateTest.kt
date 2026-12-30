package com.example.ourworld.feature.ai.state

import com.example.ourworld.feature.ai.CreativeStoryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterStateTest {
    @Test fun reviewingConfirmedStateDoesNotAskForNewFacts() {
        assertTrue(asksAboutState("你穿了啥？之前吃过什么？"))
        assertTrue(asksAboutState("你在干嘛"))
        assertFalse(asksAboutState("窗外有一只鸟。"))
        assertFalse(asksAboutState("你明天打算穿什么？"))
        assertFalse(asksAboutState("你想吃什么？"))
    }

    private val role = StateOwner("a", "小蓝", StateScope.Role, StateSnapshot())
    private val baseline = StateBaseline(StateSchema.characterDefaults(), listOf(role))

    @Test fun defaultFieldsAreEditableAndHaveStableIds() {
        val schema = baseline.schema
        assertTrue(schema.isValid())
        assertEquals(schema, StateSchema.characterDefaults())
        assertEquals(listOf("/位置", "/穿着", "/身体状况", "/情绪", "/动作"),
            schema.fields.map { it.path })
        assertTrue(schema.fields.all { it.kind == StateKind.Text })
        assertEquals("built-in:action", schema.fields.last().id)
        assertTrue(schema.fields.none { it.locked })
        assertTrue(schema.forScope(StateScope.Role).single { it.id == "overview" }.locked)
        assertTrue(schema.forScope(StateScope.Scene).isEmpty())
    }

    @Test fun customSchemaDoesNotGainUnwantedPresets() {
        val schema = StateSchema(listOf(StateField("wing", "/外观/翼")))
        assertEquals(listOf("/当前状态", "/外观/翼"), schema.forScope(StateScope.Role).map { it.path })
        assertFalse(StateSchema(listOf(StateField("old", "/当前状态"))).isValid())
        assertFalse(StateSchema(listOf(StateField("a", "/外观"), StateField("b", "/外观/翼"))).isValid())
        assertTrue(StateSchema(emptyList()).forScope(StateScope.Role).single().locked)
        val cleared = baseline.copy(schema = StateSchema(emptyList()))
        assertFalse(cleared.canTrackChanges())
        assertFalse("stateChanges" in mainlineStateContextSections(cleared).legacy)
        assertFalse("/当前状态" in mainlineStateContextSections(cleared).legacy)
    }

    @Test fun readOnlyOrEmptyBaselineDoesNotAskForChanges() {
        val empty = baseline.copy(owners = emptyList())
        assertFalse(empty.canTrackChanges())
        assertEquals("", stateContext(empty))
        val locked = baseline.copy(schema = StateSchema(listOf(StateField("a", "/姓名", locked = true))))
        assertFalse(locked.canTrackChanges())
        assertFalse(stateContext(locked).contains("stateChanges"))
    }

    @Test fun nextPromptContainsCurrentValueAndSingleProtocol() {
        val changed = baseline.copy(owners = listOf(role.copy(snapshot = StateSnapshot("""{"穿着":"蓝外套"}""", 4))))
        val prompt = stateContext(changed)
        assertTrue(prompt.contains("""角色:小蓝 {"穿着":"蓝外套"}"""))
        assertEquals(1, Regex("蓝外套").findAll(prompt).count())
        assertTrue(prompt.contains("op=set"))
        assertTrue(prompt.contains("stateChanges"))
        assertTrue(prompt.contains("evidence"))
    }

    @Test fun duplicateLinesOrItemsCollapseButDistinctFactsKeepOrder() {
        assertEquals(listOf("银钥匙", "铜钥匙", "银钥匙×2"),
            distinctStateItems(listOf("银钥匙", " 铜钥匙 ", "银钥匙", " ", "银钥匙×2", "铜钥匙")))
    }

    @Test fun evidenceDoesNotAcceptSpeculationOrCrossQuestionBoundary() {
        val evidence = StateEvidence("小蓝换上了蓝外套。要不要戴帽子？她坐下了。", "如果她去了海边。她想穿雨衣。她回忆起打开门的那天。")
        assertTrue(evidence.contains("换上了蓝外套"))
        assertTrue(evidence.contains("她坐下了。"))
        for (quote in listOf("戴帽子", "去了海边", "穿雨衣", "打开门", "蓝外套。她坐下了", "凭空出现的裙子", "　")) {
            assertFalse(quote, evidence.contains(quote))
        }
    }

    @Test fun evidenceAcceptsTypographyAndParenthesizedActionNotTheQuestion() {
        val evidence = StateEvidence("（小蓝拿起了Ａ号钥匙）“你来吗？”")
        assertTrue(evidence.contains("小蓝拿起了 A 号钥匙"))
        assertFalse(evidence.contains("你来"))
    }

    @Test fun invalidTargetLockedFieldAndUnsupportedPathFailWithoutWrites() {
        val both = baseline.copy(owners = listOf(role, role.copy(id = "b", name = "小白")))
        val change = StateChange(null, "set", "/穿着", "蓝外套", "小蓝换上蓝外套")
        for (op in listOf(change, change.copy(target = role.target, path = "/当前状态"),
            change.copy(target = role.target, path = "/不存在"), change.copy(target = "角色:幽灵"),
            change.copy(target = role.target, evidence = "小蓝换上红外套"))) {
            val result = prepareStateCommit(both, listOf(op), "小蓝换上蓝外套。", "")
            assertTrue(result.writes.isEmpty())
            assertNotNull(result.problem)
        }
    }

    @Test fun emptyBatchAndConcurrentEditsDoNotOverwriteAnotherTurn() {
        val proposal = prepareStateCommit(baseline, emptyList(), "她微笑着。", "")
        assertTrue(proposal.writes.isEmpty())
        assertNull(CreativeStoryState.problem(baseline, proposal))
        for (next in listOf(role.copy(name = "另一角色"), role.copy(snapshot = StateSnapshot(version = 1)))) {
            assertNotNull(CreativeStoryState.problem(baseline.copy(owners = listOf(next)), proposal))
        }
    }

    @Test fun streamingPreviewHidesMetadataAcrossChunkBoundaries() {
        val stream = JsonReplyPreview()
        val raw = """{"reply":"小蓝\n\uD83C\uDF19","stateChanges":[{"path":"/穿着"}]}"""
        val visible = raw.map { stream.accept(it.toString()) }.joinToString("")
        assertEquals("小蓝\n🌙", visible)
        assertEquals("", stream.remaining(visible))
        assertNull(stream.remaining("不同内容"))
    }

    @Test fun explicitFactsRequireActualActionsAndSeparateRoles() {
        val defaults = baseline.copy(owners = listOf(role, role.copy(id = "b", name = "小白")))
        val scene = "小蓝穿着白外套，吃了面。小白正在看书。她喝了茶。"
        assertEquals(listOf("白外套", "看书"), defaults.explicitFacts(scene).map { it.value })
        // The five-field preset no longer includes meals. Only extract them when actually configured.
        val both = defaults.copy(schema = StateSchema(defaults.schema.fields +
            StateField("built-in:meals", "/饮食记录", kind = StateKind.List)))
        val facts = both.explicitFacts(scene)
        assertEquals(listOf("白外套", "面", "看书"), facts.map { it.value })
        assertEquals(listOf("角色:小蓝", "角色:小蓝", "角色:小白"), facts.map { it.target })
        assertTrue(both.explicitFacts("小白没吃饭。小蓝想喝咖啡。小蓝吃了蛋糕吗？“小蓝穿着雨衣。”").isEmpty())
        assertTrue(both.explicitFacts("小白喝了牛奶。").single().target == "角色:小白")
        assertTrue(both.withFacts(facts, facts).size == facts.size)
    }

    @Test fun anotherNamedActorCannotSupplyEvidenceForThisRole() {
        val both = baseline.copy(owners = listOf(role, role.copy(id = "b", name = "小白")))
        val mixed = StateChange(role.target, "set", "/穿着", "蓝外套", "小白穿上蓝外套")
        assertNotNull(prepareStateCommit(both, listOf(mixed), "小白穿上蓝外套。", "").problem)
    }
}
