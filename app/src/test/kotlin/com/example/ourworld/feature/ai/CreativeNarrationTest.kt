package com.example.ourworld.feature.ai

import org.junit.Assert.*
import org.junit.Test

class CreativeNarrationTest {
    private val cast = listOf(CreativeCharacter("a", "林安", "修复师"), CreativeCharacter("b", "林安然", "钟表匠"))

    @Test fun overlappingNamesSelectOnlyTheCorrectCardAndContact() {
        assertEquals(listOf("b"), cast.mentionedIds("请林安然接话。"))
        assertEquals(setOf("b"), interactionParticipants(cast, "", "林安然走来。", emptyList(), null, false))
        assertEquals(setOf("a", "b"), interactionParticipants(cast, "林安问林安然。", "", emptyList(), null, false))
    }

    @Test fun onlyAnExplicitSpeakerIsAssigned() {
        assertEquals("林安然", addressedSpeaker(cast, CreativeInput(true, "", "林安然，你呢？")))
        assertEquals("林安", addressedSpeaker(cast, CreativeInput(true, "只让林安回答。", "接下来呢？")))
        assertNull(addressedSpeaker(cast, CreativeInput(true, "我请林安吃饭。", "接下来呢？")))
        assertNull(addressedSpeaker(cast, CreativeInput(true, "", "林安和林安然，你们呢？")))
        assertTrue(identityQuestion.containsMatchIn("你负责什么？手里拿着什么？"))
        assertFalse(identityQuestion.containsMatchIn("你穿的是什么？"))
    }

    @Test fun fullNamesAndJobsKeepTheirOrderAcrossTurnsWithLongProfiles() {
        val cards = cast.map { it.copy(profile = it.profile + "长".repeat(1600)) }
        for (role in cards) {
            val prompt = creativeCharacterContext(cards, role.name, emptyList(), 450, false)
            assertTrue(prompt.contains("【林安】\n修复师"))
            assertTrue(prompt.contains("【林安然】\n钟表匠"))
            assertTrue(prompt.indexOf("修复师") < prompt.indexOf("钟表匠"))
            val direction = novelDirection(cards, null, role.name)
            assertTrue("「林安」对应修复师" in direction && "「林安然」对应钟表匠" in direction)
        }
        assertEquals("", novelDirection(cast.take(1), null, null))
    }

    @Test fun projectionHandlesTokenBoundariesAndNestedSpeech() {
        val prose = NovelProse("林安然")
        val raw = "我看着你说：“我问过‘你是谁’，你还记得吗？”林安向你挥手。林安然说：「你呢？」"
        val text = raw.map { prose.accept(it.toString()) }.joinToString("") + prose.finish()
        assertEquals("林安然看着我说：“我问过‘你是谁’，你还记得吗？”林安向我挥手。林安然说：「你呢？」", text)
        assertEquals("", prose.finish())
    }

    @Test fun paragraphBreaksAndQuotedSpeechSurviveTinyStreamChunks() {
        val prose = NovelProse("林安")
        val source = "林安指着牌上的“西门”。\n\n“你从哪边来？”\n\n林安然走向你。"
        val output = source.map { prose.accept(it.toString()) }.joinToString("") + prose.finish()
        assertEquals(source.replace("走向你", "走向我"), output)
    }

    @Test fun uncertainSubjectGroupAndDirectSpeechArePreserved() {
        val prose = NovelProse(null)
        val raw = "我看着你。你们两人你追我赶。林安说：你是我的朋友。林安然笑着望向你"
        assertEquals(raw.dropLast(1) + "我", prose.accept(raw) + prose.finish())
        assertEquals("你是谁？", prose.accept("你是谁？") + prose.finish())
    }

    @Test fun compactAnswerIsAttributedOnce() {
        val line = "林安答道：\n\n“我穿着灰毛衣。”"
        assertEquals(line, namedAnswer("林安", "林安答道：“我穿着灰毛衣。”"))
        assertEquals(line, namedAnswer("林安", "林安：“我穿着灰毛衣。”"))
        assertEquals(line, namedAnswer("林安", line))
        assertEquals("", namedAnswer("林安", "  "))
    }
}
