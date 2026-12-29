package com.example.ourworld.feature.ai

import com.example.ourworld.feature.ai.state.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Fictional four-role fixture; no original user response or role data is used. */
class StateJsonWrapperParserTest {
    private val owners = listOf("甲同学", "乙同学", "丙同学", "丁同学").mapIndexed { index, name ->
        StateOwner("fiction-${index}", name, StateScope.Role, StateSnapshot())
    }
    private val defaults = StateSchema.legacyCharacterDefaults()
    private val baseline = StateBaseline(defaults, owners)
    private fun op(owner: StateOwner = owners.first(), path: String = "/穿着",
                   value: Any = "灰色外套") = JSONObject().put("target", owner.target)
        .put("path", path).put("op", "set").put("value", value)
    private val allChanges get() = owners.flatMapIndexed { index, owner ->
        listOf(
            op(owner, "/位置", "阅览室${index + 1}号座位"),
            op(owner, "/穿着", listOf("灰色外套", "黄色毛衣", "蓝色衬衫", "棕色夹克")[index]),
            op(owner, "/身体状况", "良好"),
            op(owner, "/情绪", "平静"),
            op(owner, "/正在做的事", "阅读杂志"),
            op(owner, "/饮食记录", JSONArray(listOf("面包"))),
            op(owner, "/随身物品", JSONArray(listOf("铅笔", "笔记本")))
        )
    }
    private fun array(vararg values: JSONObject) = JSONArray(values.toList()).toString()
    private fun marked(body: String, suffix: Boolean = false): String =
        if (suffix) """{"stateChanges":$body,"type":"json_object"}"""
        else """{"type":"json_object","stateChanges":$body}"""
    private fun accepted(raw: String, frame: StateBaseline = baseline): StatePlan =
        inspectCurrentStateChanges(raw, frame).let { result ->
            assertNull("Unexpected issue: ${result.issue}", result.issue)
            assertNotNull("Complete packet must be accepted", result.plan)
            requireNotNull(result.plan)
        }
    private fun rejected(raw: String, frame: StateBaseline = baseline,
                         issue: StatePlanIssue? = null) {
        val result = inspectCurrentStateChanges(raw, frame)
        assertNull("A malformed packet must never produce a partial plan", result.plan)
        assertNotNull(result.issue)
        if (issue != null) assertEquals(issue, result.issue)
    }

    @Test fun exactFourRolesSevenFieldsMarkerBeforeOrAfterRetainsAllOperations() {
        val operations = allChanges
        val body = JSONArray(operations).toString()
        for (raw in listOf(marked(body), marked(body, true),
                " \t\n" + marked(body) + "\n ")) {
            val changes = accepted(raw).changes
            assertEquals(28, changes.size)
            operations.zip(changes).forEach { (expected, actual) ->
                assertEquals(expected.getString("target"), actual.target)
                assertEquals(expected.getString("path"), actual.path)
                assertEquals("set", actual.op)
                assertEquals(expected.get("value").toString(), actual.value.toString())
            }
            assertEquals(7, changes.groupBy { it.target }.values.map { it.size }.distinct().single())
        }
    }

    @Test fun acceptedOldFormatsAndEmptyPacketRemainCompatible() {
        val body = array(op())
        assertEquals(1, accepted("""{"stateChanges":$body}""").changes.size)
        assertEquals(1, accepted(body).changes.size)
        for (raw in listOf(marked(body), marked(body, true), """{"stateChanges":$body}""")) {
            assertEquals(1, accepted("\u0060\u0060\u0060json\n$raw\n\u0060\u0060\u0060").changes.size)
        }
        assertEquals(0, accepted(marked("[]")).changes.size)
        assertEquals(0, accepted(marked("[]", true)).changes.size)
        assertEquals(0, accepted("[]").changes.size)
    }

    @Test fun optionalMarkerRequiresExactStringNotNearbyValuesOrOtherTypes() {
        val body = array(op())
        for (bad in listOf("\"JSON_OBJECT\"", "\"json_object \"", "\" json_object\"", "\"json_schema\"", "\"object\"",
                "null", "true", "7", "{}", "[]", "\"\"")) {
            rejected("""{"type":$bad,"stateChanges":$body}""", issue = StatePlanIssue.Format)
            rejected("""{"stateChanges":$body,"type":$bad}""", issue = StatePlanIssue.Format)
        }
    }

    @Test fun unknownRootKeysAndMissingRequiredArrayRemainInvalid() {
        val body = array(op())
        for (raw in listOf(
            """{"type":"json_object"}""",
            """{"type":"json_object","notes":"sample","stateChanges":$body}""",
            """{"type":"json_object","stateChanges":$body,"notes":"sample"}""",
            """{"stateChanges":$body,"type":"json_object","notes":null}""",
            """{"type":"json_object","state_changes":$body}""",
            """{"Type":"json_object","stateChanges":$body}""",
            """{"type":"json_object","stateChanges":null}""",
            """{"type":"json_object","stateChanges":{}}""",
            """{"type":"json_object","stateChanges":$body} trailing""",
            marked(body).dropLast(1)
        )) rejected(raw, issue = StatePlanIssue.Format)
    }

    @Test fun duplicateRootKeysCannotShadowOrRepeatWholeArray() {
        val body = array(op())
        for (raw in listOf(
            """{"type":"json_object","type":"json_object","stateChanges":$body}""",
            """{"type":"json_object","stateChanges":$body,"type":"json_object"}""",
            """{"stateChanges":$body,"type":"json_object","type":"json_object"}""",
            """{"stateChanges":$body,"type":"json_object","stateChanges":[]}""",
            """{"type":"json_object","stateChanges":[],"stateChanges":$body}""",
            """{"stateChanges":$body,"stateChanges":[]}"""
        )) rejected(raw)
    }

    @Test fun markerIsNotAllowedInOperationOrLegacyStatePlan() {
        val extra = op().put("type", "json_object")
        rejected(marked(array(extra)), issue = StatePlanIssue.Format)
        rejected(marked(array(op().put("notes", "sample"))), issue = StatePlanIssue.Format)
        for (raw in listOf(
            """{"type":"json_object","statePlan":${array(op())}}""",
            """{"statePlan":${array(op())},"type":"json_object"}"""
        )) {
            assertNull(inspectStatePlan(raw, baseline).plan)
        }
        assertEquals(1, inspectStatePlan("""{"statePlan":${array(op())}}""", baseline).plan!!.changes.size)
    }

    @Test fun markerNeverRelaxesUnknownOrAmbiguousRoleValidation() {
        val unknown = op().put("target", "角色:未声明")
        val mixed = allChanges + unknown
        rejected(marked(JSONArray(mixed).toString()), issue = StatePlanIssue.Target)
        val ambiguous = baseline.copy(owners = owners + owners.first().copy(id = "other-fiction"))
        rejected(marked(array(op())), ambiguous, StatePlanIssue.Target)
        val scene = StateOwner("fiction-scene", "场景", StateScope.Scene, StateSnapshot())
        rejected(marked(array(op().put("target", scene.target))),
            baseline.copy(owners = owners + scene), StatePlanIssue.Path)
    }

    @Test fun invalidPathLockedFieldAndWrongTypesRejectEntirePacket() {
        val lockedFields = defaults.fields.map { if (it.path == "/穿着") it.copy(locked = true) else it }
        val locked = baseline.copy(schema = StateSchema(lockedFields))
        rejected(marked(array(op(owners[1], "/位置", "走廊"), op())), locked, StatePlanIssue.Locked)
        rejected(marked(array(op(), op(path = "/未配置"))), issue = StatePlanIssue.Path)
        for (bad in listOf(
            op(owners[1], "/穿着", 3),
            op(owners[1], "/随身物品", "铅笔"),
            op(owners[1], "/饮食记录", JSONArray(listOf(1))),
            op(owners[1], "/情绪", JSONObject().put("bad", 1)),
            op(owners[1], "/身体状况", JSONObject.NULL)
        )) rejected(marked(array(op(), bad)), issue = StatePlanIssue.Type)
    }

    @Test fun duplicateOperationsAndUnknownOperationsStayRejected() {
        rejected(marked(array(op(), op())), issue = StatePlanIssue.Duplicate)
        rejected(marked(array(op(), op().put("target", owners.first().name))), issue = StatePlanIssue.Duplicate)
        val repeatedKey = """{"target":"${owners.first().target}","path":"/穿着","op":"set","value":"甲","value":"乙"}"""
        rejected(marked("[$repeatedKey]"), issue = StatePlanIssue.Duplicate)
        for (bad in listOf(
            op(owners[1]).put("op", "replace"),
            op(owners[1]).apply { remove("op") },
            op(owners[1]).put("op", "remove"),
            op(owners[1], "/饮食记录").put("op", "remove").apply { remove("value") }
        )) rejected(marked(array(op(), bad)), issue = StatePlanIssue.Operation)
        val remove = op().put("op", "remove").apply { remove("value") }
        val acceptedRemove = accepted(marked(array(remove))).changes.single()
        assertEquals("remove", acceptedRemove.op)
        assertNull(acceptedRemove.value)
    }

    @Test fun customFieldTypesAndScopeIsolationRemainStrict() {
        val scene = StateOwner("fiction-scene", "场景", StateScope.Scene, StateSnapshot())
        val schema = StateSchema(defaults.fields + listOf(
            StateField("count", "/计数", kind = StateKind.Number),
            StateField("flag", "/准备完毕", kind = StateKind.Flag),
            StateField("sceneLight", "/灯光", scope = StateScope.Scene)
        ))
        val frame = StateBaseline(schema, owners + scene)
        assertEquals(3, accepted(marked(array(op(path = "/计数", value = 3),
            op(path = "/准备完毕", value = true), op(scene, "/灯光", "明亮"))), frame).changes.size)
        rejected(marked(array(op(path = "/计数", value = "3"))), frame, StatePlanIssue.Type)
        rejected(marked(array(op(path = "/准备完毕", value = "true"))), frame, StatePlanIssue.Type)
        rejected(marked(array(op(path = "/灯光"))), frame, StatePlanIssue.Path)
        rejected(marked(array(op(scene, "/计数", 3))), frame, StatePlanIssue.Path)
    }

    @Test fun nativeContractStaysCanonicalAndStrictWithoutNewPromptWording() {
        val schema = JSONObject(currentStateSchema(baseline))
        val props = schema.getJSONObject("properties")
        assertEquals(1, props.length())
        assertTrue(props.has("stateChanges"))
        assertFalse(props.has("type"))
        assertFalse(schema.getBoolean("additionalProperties"))
        assertEquals(1, schema.getJSONArray("required").length())
        assertEquals("stateChanges", schema.getJSONArray("required").getString(0))
        val emptySchema = JSONObject(currentStateSchema(baseline.copy(schema = StateSchema(emptyList()))))
        assertEquals(0, emptySchema.getJSONObject("properties").getJSONObject("stateChanges").getInt("maxItems"))
        assertEquals(APPROVED_HISTORY_EXTRACTION, FULL_CURRENT_STATE_RULE)
        assertEquals(APPROVED_HISTORY_CONTRACT, FULL_CURRENT_STATE_PROTOCOL)
    }
}
