package com.example.ourworld.feature.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OneLineStoryTest {
    private val direction = "让阿凛拿着那把铜钥匙回到原处。"
    private val author = "阿凛是修表匠，从不碰机械以外的东西。"
    private val summary = "阿凛和弟弟失散，最后在站台见过他。"
    private val tail = "她在路灯下捡到刻有弟弟名字的铜钥匙。"
    private val source = StorySource("copy", "chat", 8L, 3L, 29L,
        "角色设定：$author\n剧情概要：$summary\n本章末尾：$tail")
    private val goal = Regex("""本次只写约 (\d+) 个汉字""")
    private fun draft(target: Int, parts: List<String> = emptyList(), seed: String = direction) =
        StoryDraft(seed, target, parts = parts, source = source)
    private fun prose(size: Int, part: Int): String = buildString {
        repeat(size) {
            append((if (it == 0) 0x4e10 + part else 0x5100 + ((it + 1379 * part) % 18000)).toChar())
            if (it % 37 == 36 && it != size - 1) append('，')
        }
        append("。")
    }
    private fun StoryPrompt.size() = checkNotNull(goal.find(prompt)?.groupValues?.get(1)?.toInt())

    @Test fun targetRulesAndUnicodeCount() {
        assertEquals(10_000, STORY_DEFAULT)
        for (bad in listOf("", "   ", "999", "30001", "2000.0", "-1000", "1234字", "+3000", "111111111111111")) {
            assertNull(bad, storyTarget(bad))
        }
        assertEquals(1000, storyTarget("1000"))
        assertEquals(30_000, storyTarget("30000"))
        assertEquals(3, hanCount("词 句。𠀀，abc😀 12？"))
        val longDirection = direction.repeat(50)
        val longSource = source.copy(facts = "完整上游设定。".repeat(8000))
        val full = StoryDraft(longDirection, 1000, source = longSource)
        assertEquals(longDirection, full.seed)
        assertEquals(longSource, full.source)
        assertEquals(full, decodeStory(encodeStory(full)))
    }

    @Test fun firstRequestIsProseAndEachChunkKeepsCanonAndRespectsNewCount() = runBlocking {
        for ((target, online) in listOf(STORY_DEFAULT to true, 1000 to false, 3231 to false, 30_000 to true)) {
            var calls = 0
            var saved = draft(target)
            val writer = OneLineWriter(online) { request ->
                assertTrue(request.prompt.contains(direction))
                assertTrue(request.prompt.contains(author))
                assertTrue(request.prompt.contains(summary))
                assertTrue(request.prompt.contains(tail))
                assertFalse(request.prompt.contains("全篇提纲"))
                assertFalse(request.prompt.contains("提纲结局"))
                assertEquals(
                    """
                    承接原作末尾，按作者指定走向续写正文，保留角色、关系及既有事实，不复述前文或强行完结。
                    默认以用户“我”的第一人称叙述，其他角色用姓名指代，不擅自给玩家起名。对白用中文双引号括起，独立成段，与旁白分开。
                    视角和排版遵从作者明确要求。
                    """.trimIndent() + "\n\n" + PLAYER_NAME_RULE,
                    request.instruction,
                )
                if (calls > 0) assertTrue(request.prompt.contains(saved.body))
                if (calls > 3) assertTrue(request.prompt.contains(saved.parts.first()))
                val amount = request.size()
                if (amount == target - saved.count) assertTrue(request.prompt.contains("不必收束全章或全书"))
                prose(amount, ++calls)
            }
            val result = writer.write(saved) {
                saved = decodeStory(encodeStory(it))
                assertEquals(it, saved)
            }
            assertEquals(calls, result.parts.size)
            assertTrue(result.finished)
            assertEquals(target, result.count)
            assertFalse(result.body.contains(tail))
            assertEquals(result, saved)
            assertEquals(result, writer.write(result) { fail("must not rewrite") })
        }
    }

    @Test fun playerRoleSnapshotSurvivesCheckpointAndEveryRetryAndSegment() = runBlocking {
        val card = PlayerRoleCard(name = "晓青", identity = "学生", personality = "沉静",
            background = "从外地迁来", relationships = "阿凛的同学", customPrompt = "用词朴素")
        val pinned = draft(2300).copy(source = source.copy(playerRole = card))
        val saved = decodeStory(encodeStory(pinned))
        assertEquals(card, saved.source!!.playerRole)
        assertEquals(PlayerRoleCard(), StorySource.decode(source.json().apply { remove("playerRole") }).playerRole)
        var calls = 0
        val writer = OneLineWriter(false) { request ->
            assertTrue(request.instruction.contains(card.prompt()))
            assertEquals(1, request.instruction.lineSequence().count { it == PLAYER_NAME_RULE })
            assertFalse(request.prompt.contains("【我的角色（玩家主角）】"))
            if (++calls == 1) "" else prose(request.size(), calls)
        }
        val done = writer.write(saved) { updated ->
            assertEquals(card, decodeStory(encodeStory(updated)).source!!.playerRole)
        }
        assertTrue(done.finished)
        assertTrue(calls > 2)
        assertEquals(2300, done.count)
    }

    @Test fun pauseAndModelFailureNeverCommitPartialReplies() = runBlocking {
        for (stop in listOf(CancellationException("pause"), IllegalStateException("timeout"))) {
            var saved = draft(2300, seed = "")
            val writer = OneLineWriter(false) {
                assertFalse(it.prompt.contains("作者给接下来的方向"))
                if (saved.count == 0) prose(it.size(), 1) else throw stop
            }
            val result = runCatching { writer.write(saved) { saved = it } }
            assertSame(stop, result.exceptionOrNull())
            val restored = decodeStory(encodeStory(saved))
            assertEquals(600, restored.count)
            var index = 1
            val continued = OneLineWriter(false) {
                assertTrue(it.prompt.contains(author))
                prose(it.size(), ++index)
            }.write(restored) {}
            assertTrue(continued.body.startsWith(restored.body + "\n\n"))
            assertEquals(2300, continued.count)
        }
    }

    @Test fun emptyPartialAndDuplicateResultsStopAfterOneRetry() = runBlocking {
        val old = draft(3000, listOf(prose(600, 1)))
        for (invalid in listOf("", "这不是完整的回复", prose(500, 2).dropLast(1), old.body, "重复".repeat(350) + "。")) {
            var calls = 0
            val writer = OneLineWriter(true) { calls++; invalid }
            val error = runCatching { writer.write(old) { fail("must not persist") } }.exceptionOrNull()
            assertTrue(error is StoryIssue)
            assertEquals(2, calls)
        }
    }

    @Test fun legacyOutlineProgressRemainsReadableWithoutSendingIt() = runBlocking {
        val old = StoryDraft(direction, 3000, "旧大纲不能并入原作", listOf(prose(600, 1)))
        val restored = decodeStory(encodeStory(old))
        assertNull(restored.source)
        assertEquals(old, restored)
        val blocked = runCatching { OneLineWriter(true) { fail("must not send a legacy outline"); "" }.write(restored) { fail() } }
        assertTrue(blocked.exceptionOrNull() is StoryIssue)
    }

    @Test fun runawayStubsAreBoundedAndFinalChunkStopsAtSentence() = runBlocking {
        var n = 0
        val runaway = runCatching {
            OneLineWriter(true) { prose(121, ++n) }.write(draft(10_000)) {}
        }
        assertTrue(runaway.exceptionOrNull() is StoryIssue)
        assertTrue(n in 1..44)
        n = 0
        val final = OneLineWriter(true) { if (++n == 1) prose(1500, 1) else prose(997, 2) }.write(draft(1_000)) {}
        assertTrue(final.finished)
        assertEquals(997, final.count)
        assertEquals(2, n)
        assertTrue(final.body.endsWith("。"))
    }
}
