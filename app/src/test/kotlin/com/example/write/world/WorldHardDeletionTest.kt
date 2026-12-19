package com.example.write.world

import com.example.ourworld.core.data.ApiError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorldHardDeletionTest {
    private val role = WorldRole("阿凛", "修表匠", "a")
    private class MemoryStore(var world: World) : WorldStore {
        override suspend fun read() = WorldBook(listOf(world), world.id)
        override suspend fun select(id: String) { check(id == world.id) }
        override fun commit(before: World, after: World) { check(before == world); world = after }
    }
    private fun repository(store: MemoryStore) = WorldRepository(store) {
        error("Deletion and editing never call a model")
    }
    private fun turn(location: String, chat: String, tick: Long, body: String) =
        WorldTurn("turn-$tick", location, body, emptyList(), tick, "", listOf(role.id), chat)

    @Test fun deletingOnlyLegacySessionDoesNotCreateAnotherOrReturnItsMemory() = runBlocking {
        val main = WorldPresets.main
        val only = sceneDefaultId(main)
        val place = "工作室"
        val other = turn(place, sceneDefaultId(place), 4, "其他场景保留")
        val deleted = turn(main, only, 7, "旧原文不再用于角色记忆")
        val store = MemoryStore(World("copy", "副本", roles = listOf(role),
            places = listOf(main, place), turns = listOf(other, deleted), tick = 7, notes = "已确认共同进度")
            .refreshMemories())
        val repo = repository(store)
        val old = store.world
        val result = repo.deleteConversation("copy", only, expected = old).active!!
        assertTrue(result.usesSavedConversations)
        assertNull(result.activeConversationId)
        assertEquals(emptyList<WorldRole>(), result.present)
        assertEquals(7L, result.tick)
        assertEquals(listOf(other), result.turns)
        assertEquals("已确认共同进度", result.notes)
        assertFalse(result.roles.single().memory.contains(deleted.userText))
        assertNull(repo.restoreLocation("copy", main, only).active!!.activeConversationId)
        val fresh = repo.createConversation("copy", "新会话", listOf(role.id)).active!!
        assertNotEquals(only, fresh.activeConversationId)
        assertTrue(fresh.localTurns.isEmpty())
        assertEquals(409, (runCatching {
            repo.deleteConversation("copy", fresh.activeConversationId!!, expected = old)
        }.exceptionOrNull() as ApiError).status)
    }

    @Test fun staleRowCannotRenameOrDeleteReplacementWithSameVisibleName() = runBlocking {
        val main = WorldPresets.main
        val place = "小径"
        val current = WorldConversation("keep",main,"会话 1",listOf(role.id),0)
        val sibling = current.copy(id="old",name="旁支")
        val side = current.copy(id="old-side",place=place)
        val old = World("copy","甲", places=listOf(main,place), place=main, roles=listOf(role),
            savedConversations=listOf(current,sibling,side), selectedConversations=mapOf(main to current.id),
            usesSavedConversations=true)
        val replacement = old.copy(savedConversations=listOf(current,sibling.copy(id="new"),side.copy(id="new-side")))
        val store = MemoryStore(replacement); val repo = repository(store)
        val conflicts = listOf(
            runCatching { repo.renameConversation("copy","old","改名",expected=old) },
            runCatching { repo.deleteConversation("copy","old",expected=old) },
            runCatching { repo.deletePlace("copy",place,expected=old) },
            runCatching { repo.deletePlace("other",place,expected=old) })
        assertTrue(conflicts.all { (it.exceptionOrNull() as? ApiError)?.status == 409 })
        assertEquals(replacement,store.world)
    }

    @Test fun deletingSceneRemovesItsSessionsVisitsAndRosterButKeepsMainAndOtherScene() = runBlocking {
        val main = WorldPresets.main
        val mainSession = defaultConversation(main)
        val place = "操场"
        val a = WorldConversation("a", place, "白天", listOf(role.id), 0)
        val b = WorldConversation("b", place, "傍晚", listOf(role.id), 2)
        val sibling = WorldConversation("other", "教室", "保留", listOf(role.id), 0)
        val store = MemoryStore(World("copy", "副本", places = listOf(main, place, "教室"), roles = listOf(role), place = place,
            turns = listOf(turn(main, mainSession.id, 1, "主线"), turn(place, a.id, 2, "要删除"),
                turn(place, b.id, 3, "也要删除"), turn(sibling.place, sibling.id, 5, "保留")),
            visits = listOf(WorldVisit(4, place, "", listOf(role.id))),
            casts = mapOf(place to listOf(role.id), sibling.place to listOf(role.id)), tick = 5,
            savedConversations = listOf(mainSession, a, b, sibling),
            selectedConversations = mapOf(place to b.id, sibling.place to sibling.id), usesSavedConversations = true))
        val repo = repository(store)
        val result = repo.deletePlace("copy", place, store.world).active!!
        assertEquals(main, result.place)
        assertEquals(5L, result.tick)
        assertEquals(listOf(main, "教室"), result.places)
        assertEquals(listOf(mainSession, sibling), result.conversations)
        assertEquals(listOf("主线", "保留"), result.turns.map { it.userText })
        assertEquals(mapOf(sibling.place to listOf(role.id)), result.casts)
        assertEquals(mapOf(sibling.place to sibling.id), result.selectedConversations)
        assertTrue(result.visits.isEmpty())
        assertEquals(422, (runCatching { repo.deletePlace("copy", main) }.exceptionOrNull() as ApiError).status)
        val recreated = repo.createPlace("copy", place).active!!.conversations.single { it.place == place }
        assertFalse(recreated.id in setOf(a.id, b.id, sceneDefaultId(place)))
    }
}
