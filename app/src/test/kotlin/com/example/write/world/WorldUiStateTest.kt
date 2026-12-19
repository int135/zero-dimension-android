package com.example.write.world

import com.example.write.Page
import com.example.write.Route
import com.example.write.WriteTrail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WorldUiStateTest {
    private val one = WorldRole("小白", "", "one")
    private val world = World("first", "游戏设计", roles = listOf(one),
        places = listOf(WorldPresets.main, "学校"), casts = mapOf("学校" to listOf("one")))
    private val school = world.copy(place = "学校")
    private val second = WorldConversation("session2", school.place, "会话 2", listOf(one.id), 0)
    private val school2 = school.copy(savedConversations = listOf(defaultConversation(school.place), second),
        selectedConversations = mapOf(school.place to second.id))

    @Test fun singleWorldRouteReturnsDirectlyToOrigin() {
        val studio = Route(Page.STUDIO, 3, 9)
        val trail = WriteTrail().open(studio).open(Route(Page.WORLD)).open(Route(Page.SETTINGS))
        val scene = WriteTrail.restore(trail.save()).back()
        assertEquals(Route(Page.WORLD), scene.current)
        assertEquals(studio, scene.back().current)
        assertEquals(Route(Page.STUDIO), scene.open(Route(Page.SHELF)).back().current)
    }

    @Test fun draftsAndAddresseesStayInOneConversationOfOneCopy() {
        val drafts = WorldDrafts()
        val other = school.copy(id = "second")
        drafts[world] = WorldDraft("主线消息")
        drafts[school] = WorldDraft("处理美术", one.id)
        drafts[school2] = WorldDraft("第二会话")
        assertEquals(WorldDraft(), drafts[other])
        drafts.prune(WorldBook(listOf(World(world.id, world.name), other), other.id))
        assertEquals("主线消息", drafts[world].text)
        assertEquals("处理美术", drafts[school].text)
        assertEquals(one.id, drafts[school].targetId)
        assertEquals("第二会话", drafts[school2].text)
        drafts.prune(WorldBook(listOf(other), other.id))
        assertEquals(WorldDraft(), drafts[school])
    }

    @Test fun renamedCharacterKeepsIdButLeavingOrDeletingCharacterClearsTarget() {
        val drafts = WorldDrafts()
        drafts[school] = WorldDraft("先做交互", one.id)
        val renamed = school.copy(roles = listOf(one.copy(name = "小蓝")))
        assertEquals(one.id, drafts[renamed].targetId)
        val left = renamed.copy(casts = mapOf("学校" to emptyList()))
        drafts.prune(WorldBook(listOf(left), left.id))
        assertEquals(WorldDraft("先做交互"), drafts[renamed])
        drafts[school] = WorldDraft("先做交互", one.id)
        val replaced = school.copy(roles = listOf(one.copy(id = "new")))
        assertEquals(WorldDraft("先做交互"), drafts[replaced])
    }

    @Test fun noPresetsAndSuggestedTitleUsesCurrentPlaceOnly() {
        assertEquals(listOf(WorldPresets.main), WorldPresets.places)
        assertEquals("会话 2", nextConversationName(school))
        assertEquals("会话 3", nextConversationName(school2))
        assertEquals("会话 2", nextConversationName(school2.copy(place = WorldPresets.main)))
    }

    @Test fun notesAreAReviewableDraftNotSilentlyTruncatedOrCommitted() {
        val initial = world.copy(notes = "昨天完成角色建模")
        val quote = "待确认的提议".repeat(200)
        assertEquals(initial.notes + "\n" + quote, progressDraft(initial.notes, quote))
        assertEquals("昨天完成角色建模", initial.notes)
        assertEquals(quote, progressDraft("", quote))
    }
}
