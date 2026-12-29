package com.example.ourworld.feature.ai

import android.content.Context
import android.content.ClipboardManager
import android.content.ContextWrapper
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.feature.ai.state.currentStateSchema
import com.example.ourworld.feature.ai.state.StateSchema
import com.example.write.WriteTheme
import com.example.write.localai.AiProfile
import com.example.write.localai.ApiChat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.cert.Certificate
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Isolated fictional diagnostic: actual split composer, state output and DB. */
class HiStateFormatUiDiagnosticTest {
    @get:Rule val ui=createComposeRule()
    private val roleName="林栀"
    private val profile="虚构同学，性格安静，喜欢读书。故事开始时林栀在图书馆靠窗座位，穿浅蓝校服，随身带一本诗集。"
    private val base get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val validOp="""{"target":"角色:林栀","path":"/穿着","op":"set","value":"浅蓝校服"}"""
    private val valid="""{"stateChanges":[$validOp]}"""
    private val formatError="JSON 格式或字段结构不符合协议"
    private val reply="林栀抬起头。"
    @Test fun standardObject()=exercise("standard"," \t\n"+valid+"\n  ",true,1)
    @Test fun bareArray()=exercise("bare","[$validOp]",true,1)
    @Test fun fencedObject()=exercise("fence","```json\n$valid\n```",true,1)
    @Test fun roleMapWrongWrapper()=exercise("role-map","""{"林栀":{"穿着":"浅蓝校服"}}""",false,0)
    @Test fun wrongArrayKey()=exercise("wrong-key","""{"state_changes":[$validOp]}""",false,0)
    @Test fun extraMetaKey()=exercise("extra-key","""{"stateChanges":[$validOp],"notes":"初始化"}""",false,0)
    @Test fun extraItemKey()=exercise("item-key","""{"stateChanges":[{"target":"角色:林栀","path":"/穿着","op":"set","value":"浅蓝校服","role":"林栀"}]}""",false,0)
    @Test fun prefixedExplanation()=exercise("prefix","以下是当前状态：\n$valid",false,0)
    @Test fun blankPublicContentIsPreservedBeforeTransportRejectsIt()=exercise(
        "blank"," \t\n ",false,0,expectedError="正文只有空白字符")
    @Test fun emptyPublicContentIsDistinguishedFromMissingContent()=exercise(
        "empty","",false,0,expectedError="聊天正文为空")
    @Test fun missingContentDoesNotExposeSeparateReasoning()=exercise(
        "reasoning",null,false,0,expectedError="没有返回可显示的正文")
    @Test fun httpRejectionDisplaysNoInventedResponseOrErrorBody()=exercise(
        "http",null,false,0,http=400,expectedError="服务拒绝了角色状态生成请求")
    @Test fun truncatedPublicContentCanBeCopiedExactly()=exercise(
        "length",valid.dropLast(3),false,0,reason="length",expectedError="角色状态生成未完整结束")
    @Test fun rejectedTerminalFrameDoesNotRevealFilteredContent()=exercise(
        "filtered","PRIVATE_FILTERED_DO_NOT_SHOW",false,0,reason="content_filter",
        expectedError="服务未接受本次内容",expectedRaw=null)
    @Test fun receiveLimitLabelsOnlyTheAvailablePrefix()=exercise(
        "oversize","x".repeat(16_004),false,0,expectedRaw="x".repeat(16_000),
        expectedError="角色状态生成超过接收范围")
    @Test fun actualLocalJsonModeCapture() {
        val file=File(base.cacheDir,"hi-real-remote-response.json")
        org.junit.Assume.assumeTrue("Actual local OpenAI-compatible fixture",file.exists())
        val packet=JSONObject(file.readText(Charsets.UTF_8))
        val choice=packet.getJSONArray("choices").getJSONObject(0)
        val raw=choice.getJSONObject("message").optString("content")
        val reason=choice.getString("finish_reason")
        val expected=File(base.cacheDir,"hi-real-remote-expectation.json")
        val config=JSONObject(expected.readText(Charsets.UTF_8))
        exercise("real-remote",raw,config.getBoolean("accept"),config.getInt("fields"),reason,
            fullSchema=StateSchema.characterDefaults())
    }
    @Test fun actualLocalNativeCapture() {
        val file=File(base.cacheDir,"hi-real-native-response.json")
        org.junit.Assume.assumeTrue("Actual local structured schema fixture",file.exists())
        val packet=JSONObject(file.readText(Charsets.UTF_8))
        val raw=packet.getJSONObject("message").optString("content")
        // The archived real native reply supplied five of seven fields. Under the
        // new full-snapshot contract the exact same public content must be rejected.
        assertEquals(5,JSONObject(raw).getJSONArray("stateChanges").length())
        exercise("real-native",raw,false,0,packet.getString("done_reason"),
            expectedError="缺少必填状态字段",fullSchema=StateSchema.characterDefaults())
    }
    private fun exercise(label:String,raw:String?,accept:Boolean,fields:Int,reason:String="stop",
                         http:Int=200,expectedError:String=if(reason=="stop")formatError else "角色状态生成未完整结束",
                         expectedRaw:String?=raw,
                         fullSchema:StateSchema=StateSchema(StateSchema.characterDefaults().fields.filter{it.path=="/穿着"})) {
        val nonce=UUID.randomUUID().toString()
        val dir=File(base.cacheDir,"hi-format-"+nonce).also{check(it.mkdir())}
        val context=object:ContextWrapper(base) {
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences("hi-format-"+nonce+"-"+name,mode)
        }
        val store=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}.newInstance(context)
        val copy=runBlocking{
            val fresh=store.copies().first()
            store.saveCharacter(fresh.id,null,roleName,profile)
            store.setStateEnabled(fresh.id,true)
            store.setAutoOverview(fresh.id,false)
            fresh
        }
        val requests=CopyOnWriteArrayList<JSONObject>()
        val stateBeforeProse=CopyOnWriteArrayList<JSONObject>()
        val api=ApiChat { endpoint ->
            assertEquals("https://fixture.invalid/chat/completions",endpoint.toString())
            object:HttpsURLConnection(URL("https://fixture.invalid")){
                private val sink=ByteArrayOutputStream()
                override fun getOutputStream()=sink
                private lateinit var req:JSONObject
                override fun getResponseCode():Int {
                    req=JSONObject(sink.toString("UTF-8"))
                    requests+=req
                    return if(req.fixtureIsExtraction())http else 200
                }
                override fun getErrorStream():InputStream =
                    """{"error":{"message":"PRIVATE_PROVIDER_BODY_DO_NOT_SHOW"}}""".byteInputStream()
                override fun getInputStream():InputStream{
                    if(req.fixtureIsExtraction()){
                        req.fixtureAssertExtractionRequest()
                        return JSONObject().put("choices",JSONArray().put(JSONObject()
                            .put("message",JSONObject().put("role","assistant")
                                .also {
                                    if(raw!=null) it.put("content",raw)
                                    if(raw==null || raw.isNotBlank()) it.put("reasoning_content","PRIVATE_REASONING_DO_NOT_SHOW")
                                })
                            .put("finish_reason",reason))).toString().byteInputStream()
                    }
                    stateBeforeProse+=runBlocking{JSONObject(store.storyState(copy.id,null,true).owners.single().snapshot.json)}
                    return req.fixtureReply(reply)
                }
                override fun connect()=Unit
                override fun disconnect()=Unit
                override fun usingProxy()=false
                override fun getCipherSuite()="fixture"
                override fun getLocalCertificates():Array<Certificate>?=null
                override fun getServerCertificates()=emptyArray<Certificate>()
            }
        }
        val model=LocalModelClient(context,AiProfile(address="https://fixture.invalid",model="qwen3.5-9b-local",enabled=true,hasKey=true),api){_,_->"fictional"}
        val repo=CreativeRepository(store,model,copy)
        val schema=runBlocking{
            repo.saveStateSchema(repo.stateBaseline(null).schema,fullSchema)
            JSONObject(currentStateSchema(repo.stateBaseline(null),fullSnapshot=true))
        }
        ui.setContent { WriteTheme { Chat(repo,remember{ChatEditor()},{},null,{},{},Modifier,"虚构测试副本",{}) } }
        val input=ui.onNodeWithTag("creative.input")
        ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        input.performTextReplacement("hi")
        ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.send") and isEnabled(),useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("creative.send",useUnmergedTree=true).performClick()
        if(accept) ui.waitUntil(15000){ui.onAllNodesWithText(reply).fetchSemanticsNodes().isNotEmpty()}
        else ui.waitUntil(15000){ui.onAllNodesWithText(expectedError,substring=true).fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        val proof=JSONObject().put("label",label).put("fictionalRole",profile)
            .put("input","hi").put("requests",JSONArray(requests.toList())).put("nativeSchema",schema)
            .put("rawStateContent",raw).put("finishReason",reason).put("accepted",accept)
        runBlocking {
            val threads=store.threads(copy.id)
            val state=JSONObject(repo.stateBaseline(threads.lastOrNull()?.id).owners.single().snapshot.json)
            proof.put("state",state).put("editorDraft",store.editor(copy.id).creativeInput.dialogue)
            proof.put("history",JSONArray(threads.flatMap{repo.history(it.id)}.map { it.text }))
            assertEquals(if(accept)fields else 0,state.length())
            val repaired = !accept && (expectedError == formatError || expectedError == "缺少必填状态字段")
            assertEquals(if(accept || repaired)2 else 1,requests.size)
            if (!accept) assertTrue(requests.all { it.fixtureIsExtraction() })
            if(accept) {
                assertEquals(1,threads.size)
                assertEquals(2,repo.history(threads.single().id).size)
                assertEquals(reply,repo.history(threads.single().id).last().text)
                val messages=requests[1].getJSONArray("messages")
                assertEquals("hi",JSONObject(messages.getJSONObject(messages.length()-1).getString("content")).getString("userSpeech"))
                proof.put("stateBeforeProse",stateBeforeProse.single())
                assertEquals(state.toString(),stateBeforeProse.single().toString())
            } else {
                assertTrue(threads.isEmpty())
                input.assertTextContains("hi")
                assertEquals("hi",store.editor(copy.id).creativeInput.dialogue)
                ui.onNodeWithText(expectedError,substring=true).assertIsDisplayed()
                proof.put("error",expectedError)
            }
        }
        // No automatic dialog. The actual Compose action must reveal the raw first-stage text.
        ui.onNodeWithText("本轮状态 JSON").assertDoesNotExist()
        val button = if (accept) {
            ui.onNodeWithTag("creative.more",useUnmergedTree=true).assertIsEnabled().performClick()
            ui.onNodeWithTag("creative.state-json",useUnmergedTree=true)
        } else ui.onNodeWithTag("creative.state-json-error",useUnmergedTree=true)
        button.performClick()
        ui.onNodeWithText("本轮状态 JSON").assertIsDisplayed()
        ui.onAllNodesWithText("PRIVATE_REASONING_DO_NOT_SHOW",substring=true).assertCountEquals(0)
        ui.onAllNodesWithText("PRIVATE_PROVIDER_BODY_DO_NOT_SHOW",substring=true).assertCountEquals(0)
        val shown=ui.onNodeWithTag("creative.state-json-raw",useUnmergedTree=true)
        val copyButton=ui.onNodeWithTag("creative.state-json-copy",useUnmergedTree=true)
        if(expectedRaw==null) {
            shown.assertDoesNotExist()
            copyButton.assertIsNotEnabled()
        } else {
            shown.assertTextEquals(expectedRaw)
            if(expectedRaw.length < 16_000) {
                copyButton.assertIsEnabled().performClick()
                val clipboard=base.getSystemService(ClipboardManager::class.java)
                ui.runOnIdle {
                    assertEquals(expectedRaw,clipboard.primaryClip?.getItemAt(0)?.text?.toString())
                    clipboard.clearPrimaryClip()
                }
            } else {
                ui.onNodeWithText("回复超过状态接收范围",substring=true).assertIsDisplayed()
                copyButton.assertIsEnabled()
            }
        }
        ui.onNodeWithTag("creative.state-json-close",useUnmergedTree=true).performClick()
        ui.onNodeWithText("本轮状态 JSON").assertDoesNotExist()
        proof.put("diagnosticRaw",expectedRaw ?: JSONObject.NULL)
        File(base.cacheDir,"hi-format-"+label+"-proof.json").writeText(proof.toString(2),Charsets.UTF_8)
        store.close()
    }
}
