package com.example.write.world

import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.estimateCreativeTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorldRepositoryTest {
    private val lin = WorldRole("林澈", "负责程序", "lin")
    private val li = WorldRole("阿梨", "负责美术", "li")
    private val seed = World("one", "同一标题",
        places = listOf(WorldPresets.main, "学校", "宿舍楼", "超市"), roles = listOf(lin, li))
    private val other = World("two", "同一标题", places = listOf(WorldPresets.main), roles = listOf(lin.copy(id = "other")))
    private class Store(var one: World, var two: World) : WorldStore {
        var onSync: (String)->Unit = {}
        override suspend fun syncPlot(copy:String) { onSync(copy) }
        var selected = one.id
        override suspend fun read() = WorldBook(listOf(one, two), selected)
        override suspend fun select(id: String) { selected = id }
        override fun commit(before: World, after: World) {
            val current = if (selected == one.id) one else two
            if (before != current) throw ApiError(409, "副本或人物已变更")
            if (after.id == one.id) one = after else two = after
        }
    }
    private val store = Store(seed, other)
    private val calls = mutableListOf<WorldRequest>()
    private val mine = """{"replies":[{"name":"林澈","text":"我来写碰撞检测。","state":"我来写碰撞检测"}]}"""
    private var answer: () -> String = { mine }
    private val repository = WorldRepository(store) {
        object : WorldModel {
            override val online = false
            override suspend fun complete(request: WorldRequest): String {
                calls += request
                return answer()
            }
        }
    }

    private suspend fun rejects(block: suspend () -> Any) {
        try {
            block()
            fail("应拒绝这次操作")
        } catch (_: ApiError) { }
    }

    @Test fun firstSceneSendUsesNewlySyncedFullOverviewAndNeverRebasesOtherScopeChanges()=runBlocking {
        store.one=seed.copy(mainline="旧总纲")
        val old=store.one
        store.onSync={ id -> assertEquals("one",id);store.one=store.one.copy(mainline="刚完成的主线：灯塔点亮。") }
        repository.send("one","我们出发。",expected=old)
        val first=calls.single()
        assertTrue(first.messages.last().text.contains("灯塔点亮") && !first.messages.last().text.contains("旧总纲"))
        assertEquals(first.plotReference,store.one.localTurns.single().plotReference)
        val before=store.one
        store.onSync={store.one=store.one.copy(mainline="新章节",roles=listOf(li))}
        rejects { repository.send("one","不要发给已换的角色",expected=before) }
        assertEquals(1,calls.size);assertEquals(1,store.one.turns.size)
        assertEquals(first.plotReference,store.one.turns.single().plotReference)
        assertEquals("",store.two.mainline)
    }

    @Test fun onlySendGeneratesAndTimeAdvancesWithoutRoomSnapshots() = runBlocking {
        repository.load()
        repository.edit("one", "做一款平台游戏", listOf(WorldPresets.main, "学校", "宿舍楼", "超市"))
        repository.updateNotes("one", "确定以白龙为主角")
        repository.move("one", "学校")
        repository.move("one", "学校")
        assertTrue(store.one.present.isEmpty())
        rejects { repository.send("one", "有人吗？") }
        repository.setCast("one", "学校", listOf("lin"))
        repository.advance("one", "周三下午")
        assertEquals(2L, store.one.tick)
        assertTrue(calls.isEmpty())
        val words = "  @林澈 先做什么？\n我说：先做原型。  "
        repository.send("one", words)
        val first = store.one.turns.single()
        assertEquals(words, first.userText)
        assertEquals(listOf("lin"), first.witnesses)
        assertEquals("周三下午", first.time)
        assertTrue(calls.single().messages.last().text.endsWith(words))
        assertEquals(1, store.one.roles.first().memories.size)
        assertTrue(store.one.roles.last().memories.isEmpty())
        repository.move("one", "宿舍楼")
        repository.setCast("one", "宿舍楼", listOf("lin"))
        assertTrue(store.one.localTurns.isEmpty())
        repository.advance("one", "周四傍晚")
        answer = { """{"replies":[{"name":"林澈","text":"我已提交新原型。","state":"已提交新原型"}]}""" }
        repository.send("one", "进展如何？")
        assertFalse(calls.last().messages.last().text.contains("我来写碰撞检测"))
        repository.move("one", "学校")
        assertEquals(listOf(first), store.one.localTurns)
        assertEquals("周四傍晚", store.one.time)
        assertEquals(7L, store.one.tick)
        assertEquals(listOf(6L, 3L), store.one.roles.first().memories.map { it.tick })
        repository.send("one", "我们继续。")
        val material = calls.last().messages.last().text
        assertTrue("我来写碰撞检测" in material && "已提交新原型" !in material)
        assertFalse("确定以白龙为主角" in material || "做一款平台游戏" in material)
        assertEquals(3, calls.size)
    }

    @Test fun castAndCopyBoundariesSurviveRenamingAndSameNameReplacement() = runBlocking {
        repository.move("one", "宿舍楼")
        repository.setCast("one", "宿舍楼", listOf("lin"))
        repository.send("one", "独密-金色沙漏")
        repository.updateNotes("one", "公开-演示时间改到周四")
        repository.move("one", WorldPresets.main)
        val main = store.one
        val group = main.request("继续", null, false).messages.last().text
        val targeted = main.request("继续", "林澈", false).messages.last().text
        val absent = main.request("继续", "阿梨", false).messages.last().text
        assertFalse("独密-金色沙漏" in targeted)
        assertFalse("独密-金色沙漏" in group || "独密-金色沙漏" in absent)
        assertFalse("公开-演示时间改到周四" in absent)
        val renamed = main.copy(roles = listOf(lin.copy(name = "林同学", persona = "建模"), li)).refreshMemories()
        assertEquals("林澈", renamed.turns.single().replies.single().name)
        val request = renamed.request("继续", "林同学", false).messages.last().text
        assertTrue("建模" in request && "林同学" in request && "独密-金色沙漏" !in request)
        val replaced = main.copy(roles = listOf(lin.copy(id = "new"), li)).refreshMemories()
        assertTrue(replaced.roles.first().memories.isEmpty())
        assertFalse("独密-金色沙漏" in replaced.request("继续", "林澈", false).messages.last().text)
        repository.select("two")
        rejects { repository.send("one", "用错副本") }
        assertTrue(store.two.turns.isEmpty())
        repository.send("two", "继续")
        assertFalse("独密" in calls.last().messages.last().text || "公开-" in calls.last().messages.last().text)
        assertEquals("other", store.two.turns.single().replies.single().roleId)
        repository.select("one")
        assertEquals(main, repository.load().active)
    }

    @Test fun aNewLocationInheritsMainlineButNotUnwitnessedOrFutureSceneText() = runBlocking {
        val canon = "已确认概要：修表匠阿凛已找到去灯塔的通行证。"
        store.one = seed.copy(mainline = canon, tick = 4, turns = listOf(
            WorldTurn("private", WorldPresets.main, "独密-金色沙漏", emptyList(), 3, "", listOf("lin")),
            WorldTurn("public", WorldPresets.main, "同行约定-看守港口", emptyList(), 4, "", listOf("lin", "li")),
            WorldTurn("future", WorldPresets.main, "未来剧情-无人知道", emptyList(), 100, "", listOf("lin", "li"))),
            notes = "共享笔记-物资已备好")
        store.two = other.copy(mainline = "另一个副本的暗号")
        repository.move("one", "学校")
        repository.setCast("one", "学校", listOf("lin", "li"))
        repository.send("one", "我们到了。")
        val material = calls.last().messages.last().text
        assertTrue(canon in material)
        assertFalse("同行约定" in material || "共享笔记" in material)
        assertFalse("独密-" in material || "未来剧情-" in material || "另一个副本" in material)
        repository.move("one", "宿舍楼")
        repository.setCast("one", "宿舍楼", listOf("li"))
        val peer = store.one.request("进展呢", "阿梨", true).messages.last().text
        assertTrue(canon in peer)
        assertFalse("独密-" in peer || "未来剧情-" in peer)
        repository.select("two")
        val isolated = store.two.request("你好", null, false).messages.last().text
        assertTrue("另一个副本的暗号" in isolated)
        assertFalse(canon in isolated)
    }

    @Test fun protocolRejectsUnknownNamesMultipleIdentitiesAndExtraOutput() = runBlocking {
        val duet = """{"replies":[{"name":"林澈","text":"交给我。"},{"name":"阿梨","text":"我来画。","state":"凭空捏造"}]}"""
        val both = seed.request("试试", null, false).parse(duet)
        assertEquals(listOf("lin", "li"), both.map { it.roleId })
        assertEquals("", both.last().state)
        val request = seed.request("@阿梨 试试", null, false)
        for (bad in listOf(mine, duet, "oops", "{}", duet.dropLast(2),
            """{"replies":[{"name":"阿梨","text":"用户：我已决定。"}]}""",
            """{"replies":[{"name":"杜撰","text":"好"}]}""")) {
            rejects { request.parse(bad) }
        }
        for (bad in listOf(duet.replace("阿梨", "林澈"), duet + "额外文字", duet.replace("阿梨", "新人"))) {
            rejects { seed.request("问", null, false).parse(bad) }
        }
        rejects { repository.send("one", "@不存在 你好") }
        rejects { repository.send("one", "@阿梨 你好", "林澈") }
        assertTrue(calls.isEmpty())
        answer = { duet }
        val completed = repository.send("one", "各位，来聊聊").active!!
        assertEquals(1, calls.size)
        assertEquals(2, completed.turns.single().replies.size)
    }

    @Test fun failedInterruptedOrStaleRequestCannotCommit() = runBlocking {
        answer = { mine.dropLast(1) }
        rejects { repository.send("one", "lost") }
        assertEquals(seed, store.one)
        answer = { throw CancellationException("stop") }
        try {
            repository.send("one", "cancelled")
            fail()
        } catch (_: CancellationException) { }
        assertEquals(seed, store.one)
        answer = { store.one = seed.copy(goal = "已修改"); mine }
        rejects { repository.send("one", "stale") }
        assertEquals("已修改", store.one.goal)
        assertTrue(store.one.turns.isEmpty())
        assertEquals(0L, store.one.tick)
    }

    @Test fun jsonCodecAndValidationPreserveSceneState() = runBlocking {
        val cast = mapOf("主线" to listOf("lin", "li"), "学校" to emptyList())
        assertEquals(cast, decodeCasts(encodeCasts(cast)))
        val text = "试试引号、📖和换行\n\"ok\""
        repository.send("one", text, "林澈")
        val turn = store.one.turns.single()
        val visit = WorldVisit(turn.tick, turn.place, turn.time, turn.witnesses)
        assertEquals(turn, decodeTurn(encodeTurn(turn), visit, turn.conversationId))
        rejects { repository.edit("one", "", listOf("学校", "学校")) }
        rejects { repository.setCast("one", "学校", listOf("other")) }
        rejects { repository.updateNotes("one", "字".repeat(801)) }
        rejects { repository.move("one", "未定义") }
        repository.move("one", "学校")
        repository.move("one", "超市")
        rejects { repository.edit("one", "旧记录不能丢", listOf("超市")) }
        assertEquals(listOf(turn), store.one.turns)
    }

    @Test fun changedRosterBlocksStaleSendAndPrivateStateIsNotPublic() = runBlocking {
        repository.setCast("one", WorldPresets.main, listOf("lin"))
        rejects { repository.send("one", "你好", "林澈", expected = seed) }
        rejects { repository.send("one", "你好", "阿梨") }
        rejects { repository.send("one", "@林澈 @阿梨 你们好") }
        assertTrue(calls.isEmpty())
        val request = store.one.request("你好", "林澈", false)
        rejects { request.parse(mine.replace("我来写碰撞检测。", "阿梨：我来代答。")) }
        repository.send("one", "私人约定", "林澈", expected = store.one)
        repository.setCast("one", WorldPresets.main, listOf("lin", "li"))
        val group = store.one.request("继续", null, false).messages.last().text
        assertFalse("私人约定" in group || "我来写碰撞检测" in group)
        repository.updateNotes("one", "旧".repeat(760) + "共同进度：程序组明天验收")
        val publicContext = store.one.request("进展？", "阿梨", false).messages.last().text
        assertFalse("程序组明天验收" in publicContext)
        assertFalse("私人约定" in publicContext)
        assertTrue("私人约定" in store.one.request("继续", "林澈", false).messages.last().text)
    }

    @Test fun sessionsInOneRoomSeparateHistoryEvenAfterInvitingThirdPerson() = runBlocking {
        val cheng = WorldRole("程远", "负责验收", "cheng")
        store.one = seed.copy(roles = listOf(lin, li, cheng))
        repository.move("one", "学校")
        repository.setCast("one", "学校", listOf("lin", "li"))
        val first = store.one.activeConversation!!
        repository.send("one", "仅最初两人知道的金色钥匙。", "林澈")
        val oldTurn = store.one.localTurns.single()
        assertEquals(listOf("lin", "li"), oldTurn.witnesses)

        repository.createConversation("one", "第二条", listOf("cheng"))
        val second = store.one.activeConversation!!
        assertNotEquals(first.id, second.id)
        assertEquals("学校", second.place)
        assertEquals(listOf(cheng), store.one.present)
        assertTrue(store.one.localTurns.isEmpty())
        assertFalse("金色钥匙" in store.one.request("继续", "程远", false).messages.last().text)
        rejects { repository.renameConversation("one", first.copy(place = "超市", id = "foreign").id, "别的地点") }
        repository.renameConversation("one", second.id, "重新开场")
        assertEquals("重新开场", store.one.activeConversation!!.name)

        repository.selectConversation("one", first.id)
        repository.setCast("one", "学校", listOf("lin", "li", "cheng"))
        assertEquals(oldTurn, store.one.localTurns.single())
        assertFalse("金色钥匙" in store.one.request("接着谈", null, false).messages.last().text)
        assertFalse("金色钥匙" in store.one.request("接着谈", "程远", false).messages.last().text)
        assertTrue("金色钥匙" in store.one.request("接着谈", "阿梨", false).messages.last().text)
        assertTrue(store.one.roles.last().memories.isEmpty())
        repository.send("one", "现在三个人都听到了。", "林澈")
        assertEquals(listOf("lin", "li", "cheng"), store.one.localTurns.last().witnesses)
        assertEquals(1, store.one.roles.last().memories.size)

        repository.selectConversation("one", second.id)
        assertEquals(listOf("cheng"), store.one.present.map { it.id })
        assertTrue(store.one.localTurns.isEmpty())
        assertFalse("三个人都听到了" in store.one.request("进展", "程远", false).messages.last().text)
        assertFalse("金色钥匙" in store.one.request("进展", "程远", false).messages.last().text)
        repository.move("one", "超市")
        rejects { repository.selectConversation("one", first.id) }
        repository.move("one", "学校")
        assertEquals(second.id, store.one.activeConversationId)
        assertEquals(2, store.one.turns.size)
    }

    @Test fun noPresetScenesAndExplicitDefaultRosters() = runBlocking {
        store.one = World("one", "新副本", roles = seed.roles)
        assertTrue(store.one.places.isEmpty())
        assertNull(store.one.activeConversation)
        repository.createPlace("one", "实验室", listOf("lin"))
        assertEquals("实验室", store.one.place)
        assertEquals(listOf("lin"), store.one.presentAt("实验室").map { it.id })
        repository.move("one", "实验室")
        assertEquals(listOf("lin"), store.one.present.map { it.id })
        repository.createConversation("one", "继承", null)
        assertEquals(listOf("lin"), store.one.present.map { it.id })
        repository.setCast("one", "实验室", listOf("lin", "li"))
        assertEquals(listOf("lin", "li"), store.one.present.map { it.id })
        repository.updateProgress("one", "写游戏", "开场")
        assertEquals("写游戏" to "开场", store.one.goal to store.one.notes)
        assertTrue(calls.isEmpty())
    }

    @Test fun legacyPresetCleanupDoesNotLoseExistingScenes() {
        val stock = listOf(WorldPresets.main, "学校", "宿舍楼", "超市")
        assertEquals(listOf(WorldPresets.main), migratedPlaces(stock, WorldPresets.main, emptySet(), emptySet()))
        assertEquals(stock, migratedPlaces(stock, "学校", emptySet(), emptySet()))
        assertEquals(stock, migratedPlaces(stock, WorldPresets.main, setOf("宿舍楼"), emptySet()))
        assertEquals(stock, migratedPlaces(stock, WorldPresets.main, emptySet(), setOf("学校")))
        val custom = stock.take(2) + "林中小屋"
        assertEquals(custom, migratedPlaces(custom, WorldPresets.main, emptySet(), emptySet()))
    }

    @Test fun rewindRetainsClockAndSiblingConversationAndContinuationNeverFakesPlayerSpeech() = runBlocking {
        rejects { repository.continueConversation("one", "林澈") }
        assertTrue(calls.isEmpty())
        repository.send("one", "保留这段。", "林澈")
        val keep = store.one.localTurns.single()
        val first = store.one.activeConversationId!!
        val output = """{"replies":[{"name":"林澈","text":"接续时我会在纸上画出示意图。"}]}"""
        answer = { output }
        repository.continueConversation("one", "林澈", expected = store.one)
        val cont = store.one.localTurns.last()
        assertTrue(cont.isContinuation)
        assertEquals("", cont.userText)
        assertEquals("林澈", calls.last().target)
        assertTrue(calls.last().messages.last().text.contains("玩家本轮没有发言"))
        assertFalse(calls.last().messages.last().text.contains("【玩家本轮原话】"))
        repository.send("one", "这个秘密片段将撤回。", "林澈")
        repository.updateProgress("one", "公开目标", "用户写的公开记录")
        repository.createConversation("one", "其他会话", listOf("lin"))
        repository.send("one", "同地点的其他会话", "林澈")
        val sibling = store.one.localTurns.single()
        rejects { repository.rewind("one", cont.id) }
        repository.selectConversation("one", first)
        repository.rewind("one", cont.id, expected = store.one)
        assertEquals(listOf(keep, sibling), store.one.turns)
        assertEquals(listOf(keep), store.one.localTurns)
        assertEquals(4L, store.one.tick)
        assertEquals("用户写的公开记录", store.one.notes)
        assertFalse(store.one.roles.first().memory.contains("秘密片段"))
        assertFalse(store.one.request("确认进度", "林澈", false).messages.last().text.contains("秘密片段"))
        repository.continueConversation("one", "林澈")
        assertEquals(5L, store.one.localTurns.last().tick)
        assertEquals(first, store.one.localTurns.last().conversationId)
    }

    @Test fun actualWorldRequestSendsFullOldProfilesAndAllAuthorizedCurrentSceneTurns() {
        val names = (1..10).map { n -> WorldRole("同".repeat(38) + n, "人设📖".repeat(900) + "角色末尾$n", "c$n") }
        val witnessed = names.map { it.id }
        val history = (1..8).map { n -> WorldTurn("t$n", seed.place, "原话".repeat(1500) + "第${n}轮玩家末尾",
            listOf(WorldReply(names.first().name, "回应".repeat(1600) + "第${n}轮角色末尾", names.first().id)),
            n.toLong(), "", witnessed) }
        // A turn not witnessed by every candidate and a sibling scene cannot leak.
        val privateTurn = history.first().copy(id="private", tick=9, userText="未共同见证秘密", witnesses=listOf("outside"))
        val foreign = history.first().copy(id="sibling", place="学校", tick=10,
            userText="隔壁会话秘密", conversationId=sceneDefaultId("学校"))
        val full = seed.copy(roles=names, tick=10, turns=history+listOf(privateTurn, foreign))
        val text = "现在要做的事".repeat(2000)
        for (online in listOf(false, true)) {
            val request = full.request(text, null, online)
            val wire = request.messages.last().text
            assertTrue(wire.endsWith(text))
            assertEquals(6, request.speakers.size)
            assertTrue(request.speakers.all { it.persona in wire })
            assertTrue(history.all { it.userText in wire && it.replies.single().text in wire })
            assertFalse("未共同见证秘密" in wire || "隔壁会话秘密" in wire)
            assertTrue(request.messages.sumOf { estimateCreativeTokens(it.text) } > 6500)
        }
    }

    @Test fun castEditorCannotOverwriteSiblingOrReclassifyOldWitnesses() = runBlocking {
        val place = store.one.place
        repository.setCast("one", place, listOf(lin.id))
        repository.send("one", "出发前的约定")
        val old = store.one.turns.single()
        val first = store.one
        val current = first.activeConversationId!!
        repository.createConversation("one", "另一个会话", listOf(li.id))
        val sibling = store.one.activeConversationId!!
        rejects { repository.setCast("one", place, emptyList(), expected = first) }
        assertEquals(listOf(li.id), store.one.present.map { it.id })
        repository.selectConversation("one", current)
        repository.setCast("one", place, listOf(li.id, li.id), expected = store.one)
        val updated = store.one
        assertEquals(listOf(li.id), updated.activeConversation!!.roleIds)
        assertEquals(listOf(li.id), updated.presentIn(sibling).map { it.id })
        assertEquals(listOf(li.id), updated.request("开始。", null, false).speakers.map { it.id })
        assertFalse(updated.request("开始。", null, false).messages.last().text.contains(old.userText))
        rejects { repository.setCast("one", place, listOf("other"), expected = updated) }
        repository.setCast("one", place, emptyList(), expected = store.one)
        assertEquals(emptyList<String>(), store.one.activeConversation!!.roleIds)
        rejects { repository.send("one", "有人吗？") }
        assertEquals(1, calls.size)
        repository.setCast("one", place, listOf(lin.id), expected = store.one)
        assertEquals(listOf(old), store.one.turns)
        assertEquals(listOf(lin.id), store.one.turns.single().witnesses)
        assertEquals(other, store.two)
    }
}
