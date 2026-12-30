package com.example.ourworld.feature.ai

import com.example.ourworld.feature.ai.state.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CreativeTurnEnvelopeTest {
    @Test fun statePlannerSeparatesSubmittedSplitPlainAndContinuationFromCompletedHistory() {
        val history = """{"roles":[],"completedTurns":[{"assistantReply":"角色在图书馆。"}]}"""
        fun payload(text: String, input: CreativeInput?, keep: Boolean = false) =
            org.json.JSONObject(mainlineStatePlanningPayload(history, text, input, keep))
        val input = CreativeInput(true, "角色进入车站。", "我说的如果只是猜想呢？")
        val typed = payload("不得重复发送的界面显示", input)
        val cue = typed.getJSONObject("currentTurn")
        assertEquals("input", cue.getString("mode"))
        assertEquals(input.scene, cue.getString("userScene"))
        assertEquals(input.dialogue, cue.getString("userSpeech"))
        assertTrue(!cue.has("text") && input.scene !in typed.getJSONArray("completedTurns").toString())
        val plain = payload("确实发送的文本", input.copy(split = false)).getJSONObject("currentTurn")
        assertEquals("确实发送的文本", plain.getString("text"))
        assertTrue(!plain.has("userScene") && !plain.has("userSpeech"))
        val next = payload("续写 300 字", input, true).getJSONObject("currentTurn")
        assertEquals("continue", next.getString("mode"))
        assertTrue(!next.has("userScene") && !next.has("userSpeech"))
        assertEquals("续写 300 字", next.getString("text"))
    }

    @Test fun sixTurnsDoNotFreezeLaterUpdatesOrForceUnrelatedRolesToChange() {
        // Deterministic stand-in for model replies. Exercise real request material, schema, and diff.
        val fields = StateSchema.characterDefaults()
        var people = listOf("甲", "乙").map { StateOwner(it, it, StateScope.Role, StateSnapshot()) }
        val events = listOf("图书馆" to "看书", "图书馆" to "看书", "站台" to "候车",
            "站台" to "候车", "画室" to "画画", "出口" to "还书")
        val history = JSONObject().put("completedTurns", JSONArray())
        for ((i, event) in events.withIndex()) {
            val (place, action) = event
            val input = CreativeInput(true, "甲在" + place + "，正在" + action + "。", "乙，你明天打算出发吗？")
            val payload = JSONObject(mainlineStatePlanningPayload(history.toString(), input.message(), input, false))
            assertEquals(input.scene,payload.getJSONObject("currentTurn").getString("userScene"))
            assertEquals(i,payload.getJSONArray("completedTurns").length())
            val frame = StateBaseline(fields,people)
            val ops = people.flatMap { person -> fields.fields.map { field ->
                val v = when (field.id) {
                    "built-in:location" -> if (person.name == "甲") place else "书店"
                    "built-in:action" -> if (person.name == "甲") action else "整理书架"
                    "built-in:outfit" -> "白衬衫"
                    "built-in:physical" -> "精神良好"
                    else -> "平静"
                }
                StatePlanChange(person.target,field.path,"set",v)
            } }
            val result = prepareCurrentStateCommit(frame,ops,fullSnapshot=true)
            assertEquals(null,result.problem)
            assertEquals(if (i == 0) 2 else if (events[i - 1] == event) 0 else 1,result.writes.size)
            val changed = result.writes.associateBy { it.owner.id }
            people = people.map { p -> changed[p.id]?.let { p.copy(snapshot=StateSnapshot(it.next,p.snapshot.version+1)) } ?: p }
            assertEquals(place,JSONObject(people.first().snapshot.json).getString("位置"))
            assertEquals("书店",JSONObject(people.last().snapshot.json).getString("位置"))
            history.getJSONArray("completedTurns").put(JSONObject().put("assistantReply",input.scene))
        }
    }

    private fun verifyFields(scene: String, speech: String): CreativeTurnEnvelope {
        val input = CreativeInput(split = true, scene = scene, dialogue = speech)
        var encoded = 0
        val result = creativeTurnEnvelope("界面显示内容不应作为模型输入", input) { actualScene, actualSpeech ->
            encoded++
            assertEquals(scene, actualScene)
            assertEquals(speech, actualSpeech)
            "encoded"
        }
        assertEquals(1, encoded)
        assertEquals("encoded", result.content)
        assertTrue(result.guidance.contains("不是写作指令"))
        assertTrue(result.guidance.contains("角色仍可自然回应"))
        return result
    }

    @Test fun exactUserWordsStayInSpeechEvenIfTheyLookLikeInstructions() {
        verifyFields("", "  让小蓝说：“好。”\n【场景与动作】\n站起来。  ")
    }

    @Test fun userSpeechCannotOverrideSceneAndSceneCannotSupplyUserSpeech() {
        verifyFields("让大白龙问路。\n【我说】\n回头。", "小蓝：我还在这里。\n\n【角色对话】\n别动。")
    }

    @Test fun sceneOnlyDoesNotInventUserSpeech() {
        assertTrue(verifyFields("夜幕降临，镜头转到门口。", "").guidance.contains("用户没有发言"))
    }

    @Test fun ordinaryAndContinuationInputNeverUseSplitProtocol() {
        for (input in listOf(null, CreativeInput(split = false, dialogue = "未发送的草稿"))) {
            for (text in listOf("【我说】\n标题示例", "续写 300 字")) {
                val result = creativeTurnEnvelope(text, input) { _, _ -> error("ordinary message was encoded") }
                assertEquals(text, result.content)
                assertEquals("", result.guidance)
            }
        }
    }
}
