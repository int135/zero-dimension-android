package com.example.write.localai

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.write.WriteBodySize
import com.example.write.WriteSettings
import com.example.write.WriteTheme
import com.example.ourworld.core.data.LocalModelClient
import com.example.write.translation.TranslationLibrary
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/** A real Settings → AI 配置 UI, using isolated preferences and an invalid domain; never makes an API request. */
class ManualApiFormTest {
    @get:Rule val ui=createComposeRule()
    private val base get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun isolated(): Context {
        val prefix="api-form-fixture-"+UUID.randomUUID()+"-"
        return object:ContextWrapper(base){
            override fun getApplicationContext():Context=this
            override fun getNoBackupFilesDir()=File(base.cacheDir,prefix)
            override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences(prefix+name,mode)
        }
    }
    private fun launch(app:Context) {
        ui.setContent {
            var settings by remember{mutableStateOf(false)}
            val host=androidx.activity.compose.LocalActivityResultRegistryOwner.current!!
            CompositionLocalProvider(LocalContext provides app, androidx.activity.compose.LocalActivityResultRegistryOwner provides host) {
                WriteTheme {
                    if(settings) AiConfigurationScreen(onBack={settings=false})
                    else WriteSettings({},WriteBodySize.MEDIUM,{}, {settings=true},{},{})
                }
            }
        }
        open()
    }
    private fun open(){
        ui.onNodeWithText("AI 配置").performClick()
        ui.onNodeWithTag("ai.api").performClick()
    }
    private fun inputs()=listOf("ai.address","ai.model","ai.key").map{ui.onNodeWithTag(it)}
    private fun checkAndroidPasswordNode(secret:String) {
        val ax=InstrumentationRegistry.getInstrumentation().uiAutomation
        var hidden=false
        var leaked=false
        fun inspect(n:android.view.accessibility.AccessibilityNodeInfo){
            if(n.packageName?.toString()!=base.packageName) return
            if(n.isPassword) hidden=true
            if(listOf(n.text,n.contentDescription,n.hintText).any{it?.contains(secret)==true}) leaked=true
            for(i in 0 until n.childCount)n.getChild(i)?.let(::inspect)
        }
        ui.waitUntil(7000){ ax.rootInActiveWindow?.let(::inspect); hidden }
        assertFalse("The visible or accessibility fields must not expose the synthetic key",leaked)
    }
    private fun waitForSettings()=ui.waitUntil(10000){ui.onAllNodesWithTag("settings.screen").fetchSemanticsNodes().isNotEmpty()}

    @Test fun newDefaultsAreEditableAndOfflineUntilExplicitSave(){
        val app=isolated();launch(app)
        val(a,m,k)=inputs()
        a.assertTextContains(DEEPSEEK);m.assertTextContains(DEFAULT_MODEL)
        ui.onNodeWithText("高级设置").assertDoesNotExist()
        ui.onNodeWithText("恢复 DeepSeek 默认值").assertDoesNotExist()
        val tops=inputs().map{it.fetchSemanticsNode().boundsInRoot.top}
        assertTrue(tops[0]<tops[1] && tops[1]<tops[2])
        assertTrue(k.fetchSemanticsNode().config.contains(SemanticsProperties.Password))
        assertFalse(AiSettings.read(app).enabled)
        assertFalse(AiSettings.read(app).hasKey)
        ui.onNodeWithTag("ai.enable").assertIsNotEnabled()
        a.performTextReplacement("https://fixture.invalid/v1");m.performTextReplacement("author-v2")
        k.performTextReplacement("synthetic-only-contact")
        checkAndroidPasswordNode("synthetic-only-contact")
        a.performTextReplacement("https://another.invalid/v1")
        ui.onNodeWithTag("ai.enable").assertIsNotEnabled()
        ui.onNodeWithTag("model.back").performClick()
        waitForSettings();assertFalse(AiSettings.read(app).hasKey)
        open();a.assertTextContains(DEEPSEEK);m.assertTextContains(DEFAULT_MODEL)
    }
    @Test fun existingCustomModelAndKeySurviveModelOnlyEditButNotChangingService(){
        val app=isolated()
        val endpoint="https://same-fixture.invalid/v1"
        val key="synthetic-only-for-encrypted-local-save"
        runBlocking {AiSettings.enable(app,endpoint,"existing-v1",key)}
        launch(app)
        val(a,m,k)=inputs()
        a.assertTextContains(endpoint);m.assertTextContains("existing-v1")
        assertEquals("",k.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        ui.onNodeWithTag("ai.enable").assertIsEnabled()
        m.performTextReplacement("manual-v2")
        ui.onNodeWithTag("ai.enable").performScrollTo().performClick();waitForSettings()
        val kept=AiSettings.read(app);assertEquals("manual-v2",kept.model);assertEquals(endpoint,kept.address)
        assertEquals(listOf("manual-v2","existing-v1"),AiSettings.savedModels(app,kept))
        assertEquals(key,AiSettings.token(app,kept))
        open();m.assertTextContains("manual-v2")
        a.performTextReplacement(endpoint+"/chat/completions/");ui.onNodeWithTag("ai.enable").assertIsEnabled()
        a.performTextReplacement("https://different-fixture.invalid/v1")
        ui.onNodeWithTag("ai.enable").assertIsNotEnabled()
        assertEquals(kept,AiSettings.read(app))
        k.performTextReplacement("second-synthetic-key")
        ui.onNodeWithTag("ai.enable").performScrollTo().performClick();waitForSettings()
        val changed=AiSettings.read(app);assertEquals("https://different-fixture.invalid/v1",changed.address)
        assertEquals(listOf("manual-v2"),AiSettings.savedModels(app,changed))
        assertEquals("second-synthetic-key",AiSettings.token(app,changed))
        val stored=app.getSharedPreferences("write_api_v1",0).all.values
        assertFalse(stored.any{it.toString().contains("second-synthetic-key")||it.toString().contains(key)})
        open();ui.onNodeWithTag("ai.forget").performScrollTo().performClick()
        ui.onNodeWithText("取消").performClick();assertEquals(changed,AiSettings.read(app))
        ui.onNodeWithTag("ai.forget").performScrollTo().performClick();ui.onNodeWithText("确认清除").performClick()
        waitForSettings();assertFalse(AiSettings.read(app).hasKey);assertFalse(AiSettings.read(app).enabled)
        assertTrue(AiSettings.savedModels(app,AiSettings.read(app)).isEmpty())
    }

    @Test fun writingAndTranslationSelectionsRemainIndependent() {
        val app = isolated()
        // 只模拟已验证文件的元数据，不做推理或网络调用。
        val dir = File(app.noBackupFilesDir,"writing-model").apply { mkdirs() }
        fun fixture(name:String):JSONObject {
            val id = UUID.randomUUID().toString()
            File(dir,id+".litertlm").writeBytes(ByteArray(4096))
            return JSONObject().put("name",name).put("id",id).put("size",4096)
        }
        val first = fixture("first.litertlm")
        val a = first.getString("id")
        val marker = File(dir,"current.json")
        marker.writeText(first.toString())
        assertEquals(a,LocalModels.writingModels(app).selectedId)
        val second = fixture("second.litertlm")
        val b = second.getString("id")
        marker.writeText(JSONObject().put("id",a).put("models",JSONArray().put(first).put(second)).toString())
        val translation = TranslationLibrary(app)
        runBlocking {
            translation.select("writing:"+a)
            AiSettings.enable(app,"https://fixture.invalid","model-a","synthetic-only")
            AiSettings.enable(app,"https://fixture.invalid","model-b","")
        }
        launch(app)
        fun choose() {
            ui.waitUntil(7000) {ui.onAllNodes(hasTestTag("ai.choose") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithTag("ai.choose").performClick()
        }
        fun use(id:String) {
            ui.onNodeWithTag("ai.option."+id).performScrollTo().performClick()
            ui.onNodeWithTag("ai.use").performClick()
            waitForSettings()
        }
        choose()
        ui.onNodeWithTag("ai.option.model-b").assertIsSelected()
        ui.onNodeWithTag("ai.option."+b).performClick()
        ui.onNodeWithText("取消").performClick()
        assertTrue(LocalModelClient(app).online)
        assertEquals(a,LocalModels.writingModels(app).selectedId)
        choose(); use(b)
        runBlocking {
            assertFalse(LocalModelClient(app).online)
            assertEquals("second.litertlm",LocalModelClient(app).hint()?.model)
            assertEquals(a,translation.selectedFile().nameWithoutExtension)
            translation.select("writing:"+b)
            translation.select("writing:"+a)
            assertEquals(b,LocalModels.writingModels(app).selectedId)
            translation.select("writing:"+b)
        }
        open(); choose(); use(a)
        assertEquals(a,LocalModels.writingModels(app).selectedId)
        assertEquals(b,translation.selectedFile().nameWithoutExtension)
        open(); choose(); use("model-a")
        val saved = AiSettings.read(app)
        assertTrue(LocalModelClient(app).online)
        assertEquals("model-a",saved.model)
        assertEquals("synthetic-only",AiSettings.token(app,saved))
        assertEquals(b,translation.selectedFile().nameWithoutExtension)
        runBlocking {
            translation.select("writing:"+a)
            assertEquals(saved,AiSettings.read(app))
            assertTrue(runCatching { LocalModels.select(app,"missing-id") }.isFailure)
            LocalModels.remove(app,b)
            assertEquals(a,translation.selectedFile().nameWithoutExtension)
            assertEquals(a,LocalModels.writingModels(app).selectedId)
            assertTrue(File(dir,a+".litertlm").isFile)
        }
    }
}
