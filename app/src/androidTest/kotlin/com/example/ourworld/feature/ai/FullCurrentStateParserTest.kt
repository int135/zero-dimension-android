package com.example.ourworld.feature.ai

import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.state.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Independent complete-state protocol checks with exclusively fictional roles. */
class FullCurrentStateParserTest {
    private val owners = listOf("测试甲", "测试乙", "测试丙", "测试丁").mapIndexed { index, name ->
        StateOwner("fiction-"+index, name, StateScope.Role, StateSnapshot())
    }
    private val scene = StateOwner("fiction-scene","测试场景",StateScope.Scene,StateSnapshot())
    private val defaults = StateSchema.characterDefaults()
    private val frame = StateBaseline(defaults, owners)
    private fun set(owner:StateOwner, path:String, value:Any)=JSONObject()
        .put("target", owner.target).put("path",path).put("op","set").put("value",value)
    private fun clear(owner:StateOwner,path:String)=JSONObject()
        .put("target",owner.target).put("path",path).put("op","remove")
    private fun values(owner:StateOwner,index:Int=0)=listOf(
        set(owner,"/位置","阅览室"+index),set(owner,"/穿着","浅蓝外套"),
        set(owner,"/身体状况","正常"),set(owner,"/情绪","平静"),set(owner,"/正在做的事","阅读杂志"),
        set(owner,"/饮食记录",JSONArray(listOf("清水"))),set(owner,"/随身物品",JSONArray(listOf("笔记本")))
    )
    private fun packet(ops:List<JSONObject>,marker:Boolean=false):String {
        val root=JSONObject()
        if(marker) root.put("type","json_object")
        return root.put("stateChanges",JSONArray(ops)).toString()
    }
    private fun parsed(raw:String,baseline:StateBaseline=frame):List<StatePlanChange> {
        val result=inspectFullCurrentStateChanges(raw,baseline)
        assertNull(result.issue)
        assertTrue(result.missing.isEmpty())
        return requireNotNull(result.plan).changes
    }
    private fun missing(raw:String, expected:Set<Pair<String,String>>, baseline:StateBaseline=frame) {
        val result=inspectFullCurrentStateChanges(raw,baseline)
        assertNull(result.plan)
        assertEquals(StatePlanIssue.Missing,result.issue)
        assertEquals(expected,result.missing.toSet())
        assertEquals(expected.size,result.missing.size)
    }

    @Test fun allTwentyEightPairsExactlyOnceWithAndWithoutMarker() {
        val ops=owners.flatMapIndexed { i,owner->values(owner,i) }
        val required=owners.flatMap{owner->defaults.fields.map{owner.target to it.path}}.toSet()
        assertEquals(28,required.size)
        assertEquals(required,requiredCurrentStateFields(frame).toSet())
        for(raw in listOf(packet(ops),packet(ops,true),JSONArray(ops).toString(),
            "```json\n"+packet(ops,true)+"\n```")) {
            val actual=parsed(raw)
            assertEquals(28,actual.size)
            assertEquals(required,actual.map{it.target to it.path}.toSet())
            val commit=prepareCurrentStateCommit(frame,actual,fullSnapshot=true)
            assertNull(commit.problem)
            assertEquals(4,commit.writes.size)
            for(write in commit.writes) {
                val expected=JSONObject()
                ops.filter{it.getString("target")==write.owner.target}.forEach { op->
                    expected.putStateValue(op.getString("path"),op.get("value"))
                }
                assertEquals(expected.toString(),JSONObject(write.next).toString())
            }
        }
    }

    @Test fun missingTailWholeRoleAndEmptyArrayReportExactPairsAndRejectBeforeCommit() {
        val ops=owners.flatMapIndexed { i,owner->values(owner,i) }
        missing(packet(ops.dropLast(1),true),setOf(owners.last().target to "/随身物品"))
        missing(packet(ops.dropLast(7)),defaults.fields.map{owners.last().target to it.path}.toSet())
        missing(packet(emptyList()),requiredCurrentStateFields(frame).toSet())
        val sparse=inspectCurrentStateChanges(packet(ops.dropLast(1)),frame).plan!!.changes
        val defense=prepareCurrentStateCommit(frame,sparse,fullSnapshot=true)
        assertNotNull(defense.problem)
        assertTrue(defense.writes.isEmpty())
        assertTrue(defense.problem!!.contains("缺少必填状态字段 1 项"))
        assertTrue(defense.problem!!.contains(owners.last().target+" /随身物品"))
        assertNull(prepareCurrentStateCommit(frame,sparse).problem)
    }

    @Test fun userReadableMissingErrorMatchesCurrentStateRequestOnlyInFullMode() {
        val ops=owners.flatMapIndexed { i,owner->values(owner,i) }
        val raw=packet(ops.dropLast(2))
        val req=CurrentStateRequest(frame,"{}",fullSnapshot=true)
        val error=try { req.decode(raw); fail("Incomplete response must reject"); null }
            catch(e:ApiError){ e }
        assertNotNull(error)
        assertEquals(422,error!!.status)
        assertTrue(error.message!!.contains("缺少必填状态字段 2 项"))
        assertTrue(error.message!!.contains(owners.last().target))
        assertTrue(error.message!!.contains("/饮食记录"))
        assertTrue(error.message!!.contains("/随身物品"))
        assertTrue(error.message!!.contains("本轮尚未发送正文；输入已保留。"))
        assertEquals(26,CurrentStateRequest(frame,"{}").decode(raw).size)
    }

    @Test fun fullSnapshotIncludesSharedFieldsOnceAndExcludesLockedDeletedImplicitFields() {
        val schema=StateSchema(listOf(
            StateField("location","/位置"),
            StateField("locked","/锁定信息",locked=true),
            StateField("count","/计数",kind=StateKind.Number),
            StateField("light","/灯光",scope=StateScope.Scene),
            StateField("open","/门打开",scope=StateScope.Scene,kind=StateKind.Flag),
            StateField("scene-lock","/手动标记",scope=StateScope.Scene,locked=true)
        ))
        val augmented=StateBaseline(schema,owners+scene)
        val expected=owners.flatMap{listOf(it.target to "/位置",it.target to "/计数")}.toSet()+
            setOf(scene.target to "/灯光",scene.target to "/门打开")
        val ops=owners.flatMap{listOf(set(it,"/位置","室内"),set(it,"/计数",2))}+
            listOf(set(scene,"/灯光","明亮"),set(scene,"/门打开",true))
        assertEquals(10,expected.size)
        assertEquals(expected,requiredCurrentStateFields(augmented).toSet())
        assertEquals(10,parsed(packet(ops),augmented).size)
        missing(packet(ops.dropLast(1)),setOf(scene.target to "/门打开"),augmented)
        for ((extra,issue) in listOf(
            set(owners[0],"/锁定信息","禁止") to StatePlanIssue.Locked,
            set(scene,"/手动标记","禁止") to StatePlanIssue.Locked,
            set(owners[0],"/当前状态","旧隐式字段") to StatePlanIssue.Path,
            set(owners[0],"/已删除字段","禁止") to StatePlanIssue.Path,
            set(owners[0],"/灯光","禁止") to StatePlanIssue.Path,
            set(scene,"/计数",3) to StatePlanIssue.Path
        )) {
            val result=inspectFullCurrentStateChanges(packet(ops+extra,true),augmented)
            assertNull(result.plan)
            assertEquals(issue,result.issue)
        }
    }

    @Test fun onlyNoWritableFieldsMayReturnEmpty() {
        for (empty in listOf(
            frame.copy(owners=emptyList()),
            frame.copy(schema=StateSchema(emptyList())),
            frame.copy(schema=StateSchema(defaults.fields.map{it.copy(locked=true)})),
            frame.copy(schema=StateSchema(listOf(StateField("scene-only","/灯光",scope=StateScope.Scene))))
        )) {
            assertEquals(0,requiredCurrentStateFields(empty).size)
            val result=parsed(packet(emptyList(),true),empty)
            assertTrue(result.isEmpty())
            val commit=prepareCurrentStateCommit(empty,result,fullSnapshot=true)
            assertNull(commit.problem)
            assertTrue(commit.writes.isEmpty())
            val native=JSONObject(currentStateSchema(empty,true)).getJSONObject("properties").getJSONObject("stateChanges")
            assertEquals(0,native.getInt("minItems"));assertEquals(0,native.getInt("maxItems"))
        }
        // Old malformed duplicate owner names must never become a successful no-field packet.
        val ambiguous=frame.copy(owners=listOf(owners[0], owners[0].copy(id="different-owner")))
        val empty=inspectFullCurrentStateChanges(packet(emptyList()),ambiguous)
        assertNull(empty.plan)
        assertNotNull(empty.issue)
        val operation=inspectFullCurrentStateChanges(packet(values(owners[0])),ambiguous)
        assertNull(operation.plan);assertEquals(StatePlanIssue.Target,operation.issue)
    }

    @Test fun sameCompleteValuesProduceNoWritesOneChangeOnlyWritesItsOwner() {
        val initialOps=owners.flatMapIndexed { i,owner->values(owner,i) }
        val initial=prepareCurrentStateCommit(frame,parsed(packet(initialOps)),true)
        val lockedSchema=StateSchema(defaults.fields+StateField("manual","/手动备注",locked=true))
        val persisted=StateBaseline(lockedSchema,initial.writes.map { write ->
            write.owner.copy(snapshot=StateSnapshot(JSONObject(write.next).put("手动备注","保留").toString(),version=3))
        })
        val same=prepareCurrentStateCommit(persisted,parsed(packet(initialOps),persisted),true)
        assertNull(same.problem);assertTrue(same.writes.isEmpty())
        val nextOps=initialOps.map { row ->
            if(row.getString("target")==owners[2].target && row.getString("path")=="/正在做的事")
                set(owners[2],"/正在做的事","收拾书包") else row
        }
        val changed=prepareCurrentStateCommit(persisted,parsed(packet(nextOps),persisted),true)
        assertNull(changed.problem);assertEquals(1,changed.writes.size)
        assertEquals(owners[2].id,changed.writes.single().owner.id)
        val after=JSONObject(changed.writes.single().next)
        assertEquals("收拾书包",after.getString("正在做的事"))
        assertEquals("保留",after.getString("手动备注"))
        assertEquals("浅蓝外套",after.getString("穿着"))
        val repeated=StateBaseline(lockedSchema,persisted.owners.map {
            if(it.id==owners[2].id) it.copy(snapshot=StateSnapshot(after.toString(),version=4)) else it
        })
        assertTrue(prepareCurrentStateCommit(repeated,parsed(packet(nextOps),repeated),true).writes.isEmpty())
    }

    @Test fun clearCountsAsCoveredButMealsRemainAppendOnlyAndDeduplicated() {
        val owner=owners[0]
        val one=StateBaseline(defaults,listOf(owner))
        val initial=prepareCurrentStateCommit(one,parsed(packet(values(owner)),one),true).writes.single()
        val stored=one.copy(owners=listOf(owner.copy(snapshot=StateSnapshot(initial.next,1))))
        val clearAndDrink=values(owner).map { row -> when(row.getString("path")){
            "/正在做的事"->clear(owner,"/正在做的事")
            "/饮食记录"->set(owner,"/饮食记录",JSONArray(listOf("清水","茶","茶")))
            else->row
        } }
        val updated=prepareCurrentStateCommit(stored,parsed(packet(clearAndDrink),stored),true)
        assertNull(updated.problem);assertEquals(1,updated.writes.size)
        val after=JSONObject(updated.writes.single().next)
        assertFalse(after.has("正在做的事"))
        assertEquals(JSONArray(listOf("清水","茶")).toString(),after.getJSONArray("饮食记录").toString())
        val noAutomaticMealRemove=clearAndDrink.map{if(it.getString("path")=="/饮食记录") clear(owner,"/饮食记录") else it}
        val invalid=inspectFullCurrentStateChanges(packet(noAutomaticMealRemove),stored)
        assertNull(invalid.plan);assertEquals(StatePlanIssue.Operation,invalid.issue)
    }

    @Test fun markersDoNotHideWrongTypesDuplicatesOrUnknownOwners() {
        val ops=owners.flatMapIndexed { i,owner->values(owner,i) }
        val bad=ops.dropLast(1)+set(owners.last(),"/随身物品","应该是列表")
        val badType=inspectFullCurrentStateChanges(packet(bad,true),frame)
        assertNull(badType.plan);assertEquals(StatePlanIssue.Type,badType.issue)
        val duplicate=ops.dropLast(1)+ops.first()
        val badDup=inspectFullCurrentStateChanges(packet(duplicate,true),frame)
        assertNull(badDup.plan);assertEquals(StatePlanIssue.Duplicate,badDup.issue)
        val outsider=StateOwner("outside","未声明",StateScope.Role,StateSnapshot())
        val badTarget=inspectFullCurrentStateChanges(packet(ops.dropLast(1)+set(outsider,"/随身物品",JSONArray()),true),frame)
        assertNull(badTarget.plan);assertEquals(StatePlanIssue.Target,badTarget.issue)
        val wrongMarker=JSONObject(packet(ops,true)).put("type","json_schema").toString()
        assertEquals(StatePlanIssue.Format,inspectFullCurrentStateChanges(wrongMarker,frame).issue)
    }

    @Test fun exactApprovedNewMainlineAndUnchangedOldSceneWordingAndSchema() {
        val main=CurrentStateRequest(frame,"{}",fullSnapshot=true).messages.first().text
        val oldScene=CurrentStateRequest(frame,"{}").messages.first().text
        assertEquals(APPROVED_HISTORY_EXTRACTION,FULL_CURRENT_STATE_RULE)
        assertEquals(APPROVED_HISTORY_CONTRACT,FULL_CURRENT_STATE_PROTOCOL)
        assertEquals(APPROVED_SCENE_EXTRACTION,CURRENT_STATE_RULE)
        assertEquals(APPROVED_SCENE_CONTRACT,CURRENT_STATE_PROTOCOL)
        assertEquals(1,main.lineSequence().count{it==APPROVED_HISTORY_EXTRACTION})
        assertEquals(1,main.lineSequence().count{it==APPROVED_HISTORY_CONTRACT})
        assertFalse(APPROVED_SCENE_EXTRACTION in main || APPROVED_SCENE_CONTRACT in main)
        assertEquals(1,oldScene.lineSequence().count{it==APPROVED_SCENE_EXTRACTION})
        assertEquals(1,oldScene.lineSequence().count{it==APPROVED_SCENE_CONTRACT})
        assertFalse(APPROVED_HISTORY_EXTRACTION in oldScene || APPROVED_HISTORY_CONTRACT in oldScene)
        assertEquals(main.substringAfter("【当前状态池】"),oldScene.substringAfter("【当前状态池】"))
        val full=JSONObject(currentStateSchema(frame,true))
        val sparse=JSONObject(currentStateSchema(frame))
        val props=full.getJSONObject("properties").getJSONObject("stateChanges")
        assertEquals(28,props.getInt("minItems"))
        assertEquals(28,props.getInt("maxItems"))
        props.remove("minItems");props.remove("maxItems")
        assertEquals(sparse.toString(),full.toString())
        assertFalse(full.getBoolean("additionalProperties"))
    }
}
