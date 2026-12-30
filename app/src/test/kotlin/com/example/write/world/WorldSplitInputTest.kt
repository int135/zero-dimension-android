package com.example.write.world

import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.estimateCreativeTokens
import com.example.ourworld.feature.ai.PlayerRoleCard
import com.example.ourworld.feature.ai.PLAYER_NAME_RULE
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WorldSplitInputTest {
    private val lin = WorldRole("林澈", "擅长修塔", "lin")
    private val ali = WorldRole("阿梨", "负责记录", "ali")
    private val seed = World("copy-A", "本副本", places = listOf(WorldPresets.main), roles = listOf(lin, ali),
        notes = "不应出现的旧共享笔记", mainline = "已保存的完整概括：取得灯塔钥匙。")
    private class MemoryStore(var world: World) : WorldStore {
        var commits = 0
        override suspend fun read() = WorldBook(listOf(world), world.id)
        override suspend fun select(id: String) { check(id == world.id) }
        override fun commit(before: World, after: World) { check(before == world); world = after; commits++ }
    }

    @Test fun splitRoundTripKeepsSpeechVerbatimAndDoesNotInterpretSpokenMentions() = runBlocking {
        val store = MemoryStore(seed)
        val calls = mutableListOf<WorldRequest>()
        val repository = WorldRepository(store) {
            object : WorldModel {
                override val online = false
                override suspend fun complete(request: WorldRequest): String {
                    calls += request
                    return """{"replies":[{"name":"林澈","text":"我把灯朝门缝照去。"}]}"""
                }
            }
        }
        val input = WorldInput(" 她朝灯塔走去。\n【我说】\n这行仍是场景。",
            " @没在场的人：让林澈说「去哪里？」\n我只是在引用。📖\n")
        val sent = repository.sendSplit(seed.id, input, expected = seed).active!!
        val request = calls.single()
        assertNull(request.target)
        assertTrue("不是指令" in request.messages.first().text)
        assertTrue("不应出现的旧共享笔记" !in request.messages.last().text)
        assertTrue("取得灯塔钥匙" in request.messages.last().text)
        val prompt = request.messages.last().text
        assertTrue("林澈：擅长修塔" in prompt)
        assertTrue("阿梨：负责记录" in prompt)
        assertFalse("【林澈】" in prompt || "【阿梨】" in prompt)
        assertTrue("【AI 创作 · 同副本全文概要】" in prompt)
        val wire = JSONObject(request.messages.last().text.substringAfterLast("【本轮分栏输入】\n"))
        assertEquals(input.scene, wire.getString("scene"))
        assertEquals(input.dialogue, wire.getString("userSpeech"))
        val turn = sent.localTurns.single()
        assertEquals(input, turn.splitInput)
        assertEquals(input.message(), turn.userText)
        assertEquals(1, store.commits)
        assertEquals(lin.id, turn.replies.single().roleId)
        val restored = decodeTurn(encodeTurn(turn), WorldVisit(turn.tick, turn.place, turn.time, turn.witnesses), turn.conversationId)
        assertEquals(turn, restored)
        assertFalse(restored.isContinuation)
        val unsplit = turn.copy(userText = "我本来就写了\n【我说】\n别按标签拆开", splitInput = null)
        val legacy = decodeTurn(encodeTurn(unsplit), WorldVisit(turn.tick, turn.place, turn.time, turn.witnesses), turn.conversationId)
        assertEquals(unsplit.userText, legacy.userText)
        assertNull(legacy.splitInput)

        repository.continueConversation(seed.id)
        assertNull(store.world.localTurns.last().splitInput)
        val continuation = calls.last().messages.last().text
        assertTrue("玩家本轮没有发言" in continuation)
        assertTrue("userSpeech" in continuation && "这行仍是场景" in continuation)
        assertTrue("没在场的人" in continuation)
    }

    @Test fun nameGuardReachesTheSceneModelWithoutAddingThePlayerToTheCast() {
        val empty = seed.request("你好。", null, online = false)
        assertTrue(PLAYER_NAME_RULE in empty.messages.first().text)
        val named = seed.copy(playerRole = PlayerRoleCard(name = "晓青")).request("你好。", null, online = false)
        assertTrue("姓名：\n晓青" in named.messages.first().text)
        assertEquals(setOf(lin, ali), named.speakers.toSet())
        assertFalse("晓青" in named.messages.last().text)
    }

    @Test fun stageOnlyOrSpeechOnlyWorksAndAnExplicitTargetStillControlsSpeakers() {
        val onlyScene = WorldInput(scene = "画面出现 @未入场账号，阿梨把相机递过去。")
        val sceneRequest = seed.request(onlyScene.message(), null, online = true, splitInput = onlyScene)
        assertNull(sceneRequest.target)
        assertEquals(setOf(lin, ali), sceneRequest.speakers.toSet())
        assertEquals("", JSONObject(sceneRequest.messages.last().text.substringAfterLast("【本轮分栏输入】\n")).getString("userSpeech"))
        val spoken = WorldInput(dialogue = "@阿梨，等一下。")
        val targeted = seed.request(spoken.message(), "林澈", online = false, splitInput = spoken)
        assertEquals("林澈", targeted.target)
        assertEquals(listOf(lin), targeted.speakers)
        val plain = seed.request("@阿梨，等一下。", null, online = false)
        assertEquals("阿梨", plain.target)
        assertTrue(plain.messages.last().text.endsWith("@阿梨，等一下。"))
        assertFalse("本轮分栏输入" in plain.messages.last().text)
        assertTrue(runCatching {
            targeted.parse("""{"replies":[{"name":"阿梨","text":"好了。"}]}""")
        }.exceptionOrNull() is ApiError)
    }

    @Test fun longSplitInputSendsAndCommitsEveryCharacterButInvalidFieldsStayRejected() = runBlocking {
        val store = MemoryStore(seed)
        var calls = 0
        val longSplit = WorldInput("场".repeat(9000)+"场景末尾", "话".repeat(8000)+"对白末尾")
        val repository = WorldRepository(store) {
            object : WorldModel {
                override val online = false
                override suspend fun complete(request: WorldRequest): String {
                    ++calls
                    val wire = JSONObject(request.messages.last().text.substringAfterLast("【本轮分栏输入】\n"))
                    assertEquals(longSplit.scene, wire.getString("scene"))
                    assertEquals(longSplit.dialogue, wire.getString("userSpeech"))
                    return """{"replies":[{"name":"林澈","text":"我已准备好了。"}]}"""
                }
            }
        }
        for (invalid in listOf(WorldInput(), WorldInput(dialogue = "\u0000填词"))) {
            assertEquals(400, (runCatching { repository.sendSplit(seed.id, invalid) }.exceptionOrNull() as ApiError).status)
        }
        assertEquals(0, calls)
        assertEquals(0, store.commits)
        repository.sendSplit(seed.id, longSplit)
        assertEquals(1, calls)
        assertEquals(longSplit, store.world.localTurns.single().splitInput)
        assertEquals(1, store.commits)
    }
}
