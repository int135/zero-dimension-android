package com.example.write.world

import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.feature.ai.*
import com.example.ourworld.feature.ai.state.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

// 使用隔离副本和固定模型输出，验证 SQLite 回放、跨会话边界和清空后再开启。
class RoleMemoryCycleTest {
    private val store = CreativeStore.get(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test fun reactionsKeepOngoingWorkButNewTasksReplaceIt() {
        val frame = StateBaseline(StateSchema.characterDefaults(),listOf(
            StateOwner("lin","小林",StateScope.Role,StateSnapshot("""{"正在做的事":"画纸鸢","穿着":"围裙"}"""))))
        val reaction = "（停下笔，望向窗外）雨下起来了。"
        val glance = StateChange("角色：小林","set","/正在做的事","望向窗外",reaction)
        assertTrue(frame.turnCommit(listOf(glance),emptyList(),reaction,"").writes.isEmpty())
        assertTrue(frame.explicitFacts("小林正在侧耳倾听。",fromReply=true).isEmpty())
        val change = "小林开始修闹钟。"
        val updated = frame.turnCommit(null,frame.explicitFacts(change),"好。",change).writes.single().next
        assertTrue("修闹钟" in updated && "围裙" in updated && "画纸鸢" !in updated)
    }

    @Test fun historicalProseIsEscapedAndNeverReplaysStateChanges() {
        val old = "林安说：\"你好\"\n林安然笑了。"
        val history = listOf(CreativeMessage(1, "user", "谁来了？", true), CreativeMessage(2, "assistant", old, true))
        val plan = packCreativeTurn("", "人设", "现在呢？", history, CreativeCheckpoint(), emptyList(), "")
        val messages = plan.withReplyFormat(INPUT_BUDGET)
        val previous = org.json.JSONObject(messages.single { it.role == "assistant" }.text)
        assertEquals(old, previous.getString("reply"))
        assertEquals(0, previous.getJSONArray("stateChanges").length())
        assertEquals("现在呢？", messages.last().text)
        assertEquals(old, plan.messages.single { it.role == "assistant" }.text)
        assertEquals(plan.messages, plan.withReplyFormat(plan.messages.sumOf { estimateCreativeTokens(it.text) }))
    }

    @Test fun namedRoleAnswersKeepOverlappingNamesAndThePlayerSeparate() {
        val frame = StateBaseline(StateSchema.characterDefaults(), listOf(
            StateOwner("a", "林安", StateScope.Role, StateSnapshot("""{"穿着":"灰毛衣"}""")),
            StateOwner("b", "林安然", StateScope.Role, StateSnapshot("""{"穿着":"白外套"}"""))))
        val question = requireNotNull(frame.roleAnswer("林安然，你穿了啥？", "林安走进来。"))
        assertEquals("林安然", question.name)
        assertTrue("白外套" in question.instruction)
        assertFalse("灰毛衣" in question.instruction)
        assertEquals("林安", frame.roleAnswer("你穿的是什么？", "只让林安回答。")?.name)
        assertNull(frame.roleAnswer("你们穿的是什么？", "林安点头。"))
        assertNull(frame.roleAnswer("我穿的是什么？", "林安点头。"))
        assertNull(frame.roleAnswer("林安和林安然穿了啥？", ""))
    }

    @Test fun immediateQuestionUsesNewOutfitWithoutMutatingTheOldSnapshot() {
        val old = StateSnapshot("""{"穿着":"灰毛衣","饮食记录":["茶"],"正在做的事":"画画"}""")
        val frame = StateBaseline(StateSchema.characterDefaults(),listOf(
            StateOwner("a","小林",StateScope.Role,old),
            StateOwner("b","小雨",StateScope.Role,StateSnapshot("""{"穿着":"白外套"}"""))))
        val query = requireNotNull(frame.stateInquiry("小林，你穿了啥，正在干嘛？",
            "小林换上了银色夹克。小林正在修钟。小林还没吃蛋糕。"))
        for (term in listOf("银色夹克","茶","修钟")) assertTrue(term in query)
        for (term in listOf("灰毛衣","白外套","画画","蛋糕")) assertFalse(term in query)
        assertTrue("灰毛衣" in frame.owners.first().snapshot.json)
        assertNull(frame.stateInquiry("你穿的是什么？",""))
        assertTrue(frame.neutralProse("风铃响了。","两声。"))
        assertFalse(frame.neutralProse("小林正在看书。","嗯。"))
    }

    @Test fun upgradePreservesOriginalHistoryAndIsolatesPreviouslyRestartedCopies() {
        android.database.sqlite.SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE copies(state_enabled INTEGER, memory_cycle INTEGER)")
            db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT)")
            db.execSQL("INSERT INTO messages VALUES(42)")
            db.execSQL("INSERT INTO copies VALUES(1,1),(1,3),(0,2)")
            store.onUpgrade(db,25,26)
            assertEquals(listOf(-1L,42L,-1L),db.queryList("SELECT COALESCE(memory_after,-1) FROM copies ORDER BY rowid"){getLong(0)})
            assertEquals(42L,db.queryList("SELECT id FROM messages"){getLong(0)}.single())
        }
    }

    @Test fun brokenUpdatesCannotDiscardExplicitFactsOrLeakIntoProse() {
        val scene = "小林穿着绿外套。小林吃了面。小林正在修钟。"
        val frame = StateBaseline(StateSchema.characterDefaults(), listOf(
            StateOwner("lin","小林",StateScope.Role,StateSnapshot())))
        val packet = """{"stateChanges":[{"target":"小林","path":"/穿着","op":"set","value":"黑衬衣"}]}"""
        val parser = StateResponseParser(online=true)
        val reply = ("收到。\n"+packet).map { parser.accept(it.toString()) }.joinToString("")
        val end = parser.finish()
        assertEquals("收到。", (reply+end.replyRemainder).trim())
        assertNull(end.changes)
        val facts = frame.explicitFacts(scene)
        val malformed = listOf(StateChange("角色:小林","set","/未声明","错误","没有依据"))
        for (changes in listOf(null,malformed,emptyList())) {
            val commit = frame.turnCommit(changes,facts,reply,scene)
            assertNull(commit.problem)
            for (term in listOf("绿外套","面","修钟")) assertTrue(term in commit.writes.single().next)
        }
    }

    @Test fun v24UpgradeRetainsStoredStatesAndDefaultsScenesToOff() {
        android.database.sqlite.SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE copies(id TEXT PRIMARY KEY,state_enabled INTEGER)")
            db.execSQL("CREATE TABLE scene_conversations(id TEXT)")
            db.execSQL("CREATE TABLE creative_story_state(changes TEXT)")
            db.execSQL("INSERT INTO copies VALUES('fixture',1)")
            db.execSQL("INSERT INTO scene_conversations VALUES('session')")
            db.execSQL("INSERT INTO creative_story_state VALUES('old')")
            store.onUpgrade(db, 24, 25)
            assertEquals(listOf(1 to 0), db.queryList("SELECT state_enabled,memory_cycle FROM copies") { getInt(0) to getInt(1) })
            assertEquals(listOf(0), db.queryList("SELECT memory_cycle FROM scene_conversations") { getInt(0) })
            assertEquals(listOf("old" to 0), db.queryList("SELECT changes,pending FROM creative_story_state") { getString(0) to getInt(1) })
        }
    }

    @Test fun creativePersistsFactsAndRejectsLateReplies() = runBlocking {
        val id = store.createChapterCopy("角色记忆回归")
        try {
            val actor = store.saveCharacter(id, null, "小林", "学生")!!
            store.saveCharacter(id, null, "小白", "老师")
            store.setStateEnabled(id, true)
            val cycle = requireNotNull(store.memoryCycle(id))
            var thread: String? = null
            suspend fun write(body: String, oldCycle: Long) {
                val state = store.storyState(id, thread, true)
                val next = prepareStateCommit(state, state.explicitFacts(body), body, "")
                assertNull(next.problem)
                val start = store.startReply(id, thread, "继续", false, emptyList(), null, false)
                thread = start.threadId
                store.finishReply(id, start, body, true, setOf(actor.id), next, true, oldCycle)
            }
            write("小林穿着白外套。小林吃了面。", cycle)
            write("小林喝了茶。小白正在写字。", cycle)
            write("小林正在看书。", cycle)
            val before = store.storyState(id, thread, true)
            val current = before.owners.single { it.id == actor.id }.snapshot.json
            for (term in listOf("白外套", "面", "茶", "看书")) assertTrue(current, term in current)
            assertFalse("写字" in current)
            store.setStateEnabled(id, false)
            assertFalse(store.hasDormantMemory(id))
            assertTrue(store.storyState(id, thread, true).owners.all { it.snapshot.json == "{}" })
            store.setStateEnabled(id, true)
            write("小林穿着旧衣。", cycle)
            val cutoff = requireNotNull(store.memoryBoundary(id))
            assertTrue(store.recent(id,thread!!,cutoff).none { "白外套" in it.text })
            assertTrue(store.storyState(id, thread, true).owners.all { it.snapshot.json == "{}" })
            assertTrue(store.storyCharacters(id, thread, true).all { it.interaction == null })
            assertEquals(8, store.history(id, thread!!).size)
            write("小林穿着蓝衬衣。", requireNotNull(store.memoryCycle(id)))
            val fresh = stateContext(store.storyState(id, thread, true))
            assertTrue("蓝衬衣" in fresh && "白外套" !in fresh && "看书" !in fresh)
        } finally { store.removeCopy(id) }
    }

    @Test fun sceneRemembersOutsideWindowWithoutMixingSessions() = runBlocking {
        val old = store.selected()
        val id = store.createAndSelect("场景回归", true)
        try {
            store.setAutoOverview(id, false)
            val role = store.saveCharacter(id, null, "小林", "学生")!!
            store.saveCharacter(id, null, "小白", "老师")
            val requests = mutableListOf<WorldRequest>()
            val model = object : WorldModel {
                override val online = false
                override suspend fun complete(request: WorldRequest): String {
                    requests += request
                    return if (requests.size == 1)
                        """{"replies":[{"name":"小林","text":"我喝了牛奶。"}],"stateChanges":[{"target":"角色:小林","op":"set","path":"/饮食记录","value":["牛奶"],"evidence":"我喝了牛奶。"}]}"""
                    else """{"replies":[{"name":"小林","text":"小林正在看书。"}],"stateChanges":[]}"""
                }
            }
            val repo = WorldRepository(WorldDatabase(store)) { model }
            suspend fun load() = requireNotNull(repo.load().active)
            val first = requireNotNull(load().activeConversationId)
            repo.toggleMemory(load())
            repo.sendSplit(id, WorldInput(scene = "小林穿着绿外套。小白吃了饼。"), target = "小林")
            val other = load().roles.single { it.name=="小白" }
            assertTrue("饼" in load().currentState(other.id))
            repeat(6) { repo.send(id, "继续") }
            val prompt = requests.last().messages.last().text
            for (term in listOf("绿外套", "牛奶", "看书")) assertTrue(prompt, term in prompt)
            val previous = load().currentState(role.id)
            // 改变状态前已超出四轮原文窗口，仍能依据 JSON 快照恢复。
            assertTrue("牛奶" in previous && "绿外套" in previous)
            assertFalse("饼" in previous)
            repo.createConversation(id, "另一场景")
            assertFalse(load().memoryEnabled)
            repo.toggleMemory(load())
            assertEquals("{}", load().currentState(role.id))
            repo.selectConversation(id, first)
            assertEquals(previous, load().currentState(role.id))
            repo.toggleMemory(load())
            assertFalse(load().memoryEnabled)
            assertTrue(load().localTurns.all { it.roleStates.isEmpty() })
            repo.toggleMemory(load())
            repo.rewind(id, load().localTurns.last().id)
            assertEquals("{}", load().currentState(role.id))
            assertEquals(6, load().localTurns.size)
            assertEquals(7, requests.size)
            val isolated = load().copy(mainline="含旧秘密的概要")
            val request = isolated.request("请回答", "小林", true) { error("重开后不查询旧私信") }
            val wire = request.messages.joinToString { it.text }
            for (term in listOf("绿外套", "牛奶", "看书", "旧秘密", "本会话 玩家")) assertFalse(term in wire)
            val misplaced = """{"replies":[{"name":"小林","text":"知道了。","stateChanges":[]}]}"""
            assertEquals("知道了。",request.parse(misplaced).single().text)
            val cut = """{"replies":[{"name":"小林","text":"听见了。"}],"stateChanges":[{"target":"""
            assertEquals("听见了。",request.parse(request.completedReply(cut,"length")).single().text)
            assertTrue(runCatching { request.completedReply(cut.substringBefore("听见"),"length") }.isFailure)
            assertTrue(runCatching { request.completedReply(cut,"content_filter") }.isFailure)
            assertTrue(runCatching { request.copy(track=false).completedReply(cut,"length") }.isFailure)
            repo.sendSplit(id, WorldInput(scene="小林穿着蓝衬衣。"),target="小林")
            val now = load().request("请继续", "小林", true).messages.last().text
            assertTrue("蓝衬衣" in now)
            assertFalse("绿外套" in now)
        } finally {
            store.select(old)
            store.removeCopy(id)
        }
    }
}
