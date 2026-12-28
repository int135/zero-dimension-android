package com.example.ourworld.feature.ai

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.ApiError
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CastGenerationTest {
    private val store = CreativeStore.get(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test fun oldWorldAndStyleRemainVerbatimOnUpgrade() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE copies(id TEXT PRIMARY KEY,prompt TEXT)")
            val original = "岛屿与灯塔\n文风：缓慢抒情"
            db.execSQL("INSERT INTO copies VALUES('a',?)", arrayOf(original))
            store.onUpgrade(db, 26, 27)
            db.rawQuery("SELECT prompt,writing_style FROM copies", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(original, cursor.getString(0))
                assertEquals("", cursor.getString(1))
                assertEquals(original, WritingSettings(cursor.getString(0), cursor.getString(1)).combined())
            }
        }
    }

    @Test fun importRequiresCurrentCopyAndNeverOverwritesExistingCharacters() = runBlocking {
        val old = requireNotNull(store.readableDatabase.activeCreativeCopy())
        val id = store.createAndSelect("临时角色测试", true)
        try {
            val roles = listOf(CastDraft("宋宁", "修理师"), CastDraft("Lynn", "导航员"))
            store.savePrompt(id, "海岛")
            store.saveWriting(id, true, "短句")
            store.saveWriting(id, false, "浮岛")
            assertEquals("浮岛\n\n【文风】\n短句", store.prompt(id))
            store.importCast(id, roles)
            val saved = store.characters(id)
            assertEquals(2, saved.size)
            val duplicate = listOf(CastDraft("柏舟", "船员"), CastDraft("lynn", "重复"))
            assertTrue(runCatching { store.importCast(id, duplicate) }.exceptionOrNull() is ApiError)
            assertEquals(saved, store.characters(id))
            store.select(old.id)
            assertTrue(runCatching { store.importCast(id, listOf(duplicate.first())) }.exceptionOrNull() is ApiError)
            assertEquals(saved, store.characters(id))
        } finally {
            store.select(old.id)
            store.removeCopy(id)
            if (!old.explicit) store.writableDatabase.execSQL("UPDATE copies SET selected=0 WHERE id=?", arrayOf(old.id))
        }
    }

    @Test fun partialBatchCanResumeAndReferencesStayOptional() = runBlocking {
        val source = CastSource(listOf(CreativeCharacter("x", "原角色", "原人设")), "原世界", "原概要")
        val spec = CastRequest(3, "设计三人", false, false, false)
        var rows = emptyList<CastDraft>()
        var calls = 0
        fun names(vararg input: String) = JSONObject().put("characters", JSONArray(input.map {
            JSONObject().put("name", it).put("profile", "测试角色$it")
        })).toString()
        val failure = runCatching {
            generateCastBatches(spec, source, false, { rows = it }) { messages ->
                for (term in listOf("原世界","原概要","原人设","原角色")) assertFalse(term in messages.last().text)
                if (++calls == 1) names("林", "张") else "{"
            }
        }
        assertTrue(failure.exceptionOrNull() is ApiError)
        assertEquals(listOf("林", "张"), rows.map { it.name })
        generateCastBatches(spec.copy(previous = rows), source, false, { rows = it }) { messages ->
            assertTrue("林" in messages.last().text)
            names("周")
        }
        assertEquals(3, rows.size)
        assertThrows(ApiError::class.java) { checkedCast(rows + rows.first(), emptyList()) }
        assertThrows(ApiError::class.java) { parseCast(names("周"), 3) }
        assertThrows(ApiError::class.java) { parseCast(names("周") + "多余文本", 1) }
        Unit
    }

    @Test fun perRoleCharacterLimitPreservesExistingAndRejectsAnEntireOversizeImport() = runBlocking {
        val prior = requireNotNull(store.readableDatabase.activeCreativeCopy())
        val copy = store.createAndSelect("角色字数合成验收", false)
        try {
            val atLimit = "设".repeat(598) + "😀。"
            val tooLong = atLimit + "字"
            assertEquals(600, characterProfileLength(atLimit))
            assertEquals(601, characterProfileLength(tooLong))
            val first = requireNotNull(store.saveCharacter(copy, null, "保留角色", atLimit))
            val saved = store.characters(copy)
            assertEquals(atLimit, first.profile)
            assertTrue(runCatching { store.saveCharacter(copy, first.id, first.name, tooLong) }.exceptionOrNull() is ApiError)
            assertTrue(runCatching { store.saveCharacter(copy, null, "超限角色", "a".repeat(601)) }.exceptionOrNull() is ApiError)
            assertTrue(runCatching {
                store.importCast(copy, listOf(CastDraft("正常候选", "可以保存。"), CastDraft("超限候选", tooLong)))
            }.exceptionOrNull() is ApiError)
            assertEquals(saved, store.characters(copy))

            // Mimic a legacy over-limit profile in this test-only row: reading/new validation
            // never truncates it, but the user can shorten the visible draft and save it.
            store.writableDatabase.execSQL("UPDATE creative_characters SET profile=? WHERE id=?", arrayOf(tooLong, first.id))
            assertEquals(tooLong, store.characters(copy).single().profile)
            assertTrue(runCatching { store.saveCharacter(copy, first.id, first.name, tooLong) }.exceptionOrNull() is ApiError)
            assertEquals(tooLong, store.characters(copy).single().profile)
            assertEquals(atLimit, store.saveCharacter(copy, first.id, first.name, atLimit)?.profile)

            // A generated over-limit candidate stays visible so it can be edited. It is never
            // clipped, and the checked persistence path rejects it until the editor fixes it.
            var candidates = emptyList<CastDraft>()
            generateCastBatches(CastRequest(1, "合成", false, false, false), CastSource(emptyList(), "", ""), true,
                { candidates = it }) {
                JSONObject().put("characters", JSONArray().put(JSONObject().put("name", "模型候选").put("profile", tooLong))).toString()
            }
            assertEquals(tooLong, candidates.single().profile)
            assertTrue(runCatching { checkedCast(candidates, emptyList()) }.exceptionOrNull() is ApiError)
            assertTrue(runCatching { store.importCast(copy, candidates) }.exceptionOrNull() is ApiError)
            assertEquals(listOf("保留角色"), store.characters(copy).map { it.name })
            store.importCast(copy, listOf(candidates.single().copy(profile=atLimit)))
            assertEquals(listOf(atLimit, atLimit), store.characters(copy).map { it.profile })
        } finally {
            store.select(prior.id)
            store.removeCopy(copy)
            if (!prior.explicit) store.writableDatabase.execSQL("UPDATE copies SET selected=0 WHERE id=?", arrayOf(prior.id))
        }
    }
}
