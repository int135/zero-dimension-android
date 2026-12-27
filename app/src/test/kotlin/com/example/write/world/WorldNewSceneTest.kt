package com.example.write.world

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorldNewSceneTest {
    private class Fake(var world: World): WorldStore {
        override suspend fun read() = WorldBook(listOf(world),world.id,true)
        override suspend fun select(id:String) = Unit
        override fun commit(before:World,after:World) { check(before==world); world=after }
    }

    @Test fun emptyCopyFirstAndLastScenesAndCustomMainName()=runBlocking {
        val actor=WorldRole("云","", "r")
        val store=Fake(World("new","新副本",roles=listOf(actor)))
        val repo=WorldRepository(store){ error("must not request model") }
        assertTrue(store.world.places.isEmpty())
        assertEquals("",store.world.place)
        assertNull(store.world.activeConversationId)
        assertTrue(store.world.present.isEmpty())
        assertTrue(runCatching{repo.createConversation("new","无场景",listOf(actor.id))}.isFailure)
        assertTrue(runCatching{repo.advance("new")}.isFailure)
        assertTrue(runCatching{repo.send("new","你好")}.isFailure)
        val main=repo.createPlace("new","主线",emptyList(),enter=true).active!!
        assertEquals(listOf("主线"),main.places)
        assertEquals("主线",main.place)
        assertNotEquals(sceneDefaultId("主线"),main.activeConversationId)
        assertTrue(main.present.isEmpty())
        val empty=repo.deletePlace("new","主线",main).active!!
        assertTrue(empty.places.isEmpty()); assertTrue(empty.conversations.isEmpty())
        assertEquals("",empty.place); assertEquals(1L,empty.tick)
        assertEquals(WorldAddress("new"),WorldLocations().valid(WorldBook(listOf(empty),"new",true),WorldAddress("new","主线",main.activeConversationId)))
        val reopened=repo.load().active!!
        assertTrue(reopened.places.isEmpty())
        val ordinary=repo.createPlace("new","教室",listOf(actor.id),enter=false).active!!
        assertEquals(listOf("教室"),ordinary.places)
        assertEquals("教室",ordinary.place)
        assertEquals(listOf(actor.id),ordinary.present.map{it.id})
        val guild=repo.createPlace("new","工会",listOf(actor.id),enter=true).active!!
            .copy(mainline="此前在城外的旅馆等待。")
        val wire=guild.request("我们开始吧",null,true).messages.last().text
        assertTrue("当前场景地点（已确定）：工会" in wire)
        assertTrue("当前角色就在该地点" in wire && "不覆盖当前场景" in wire)
        assertTrue("此前在城外的旅馆等待" in wire)
        assertEquals("工会",guild.place)
    }
}
