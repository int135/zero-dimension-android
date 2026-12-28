package com.example.ourworld.feature.ai

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.write.R
import com.example.write.WriteTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SharedPlotReferenceTest {
    @get:Rule val ui=createComposeRule()
    @Test fun quoteEntersActualStudioComposerAndReadsOnlyFrozenReference(){
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(base.cacheDir,"synopsis-fixture-"+UUID.randomUUID())
        check(dir.mkdir())
        val isolated=object:ContextWrapper(base){
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
        }
        val ctor=CreativeStore::class.java.getDeclaredConstructor(Context::class.java)
        ctor.isAccessible=true
        val store=ctor.newInstance(isolated)
        val copy=runBlocking { store.copies().first() }
        // No real config read and no available model. Only real local storage + actual UI are exercised.
        val repo=CreativeRepository(store,LocalModelClient(isolated,localOnly=true),copy)
        runBlocking {
            // Record while enabled, then verify that turning it off preserves the frozen historical reference.
            store.setAutoOverview(copy.id,true)
            val start=store.startReply(copy.id,null,"虚构输入",false,emptyList(),
                StoryMemoryUse(AiThread("shared:"+copy.id,"同副本全文概要"),"灯塔点亮。","v1"),false,"早期曾见白帆。")
            store.finishReply(copy.id,start,"虚构回复。",true,emptySet(),null,true)
            store.setAutoOverview(copy.id,false)
        }
        ui.setContent { WriteTheme { Chat(repo,remember{ChatEditor()},{},null,{},{},Modifier,"测试",{}) } }
        ui.waitUntil(10000){ ui.onAllNodes(hasTestTag("creative.plot-reference") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("creative.plot-reference").performClick()
        ui.waitUntil(5000){ui.onAllNodesWithText("灯塔点亮。").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("早期曾见白帆。").assertIsDisplayed()
        ui.onNodeWithText("关闭").performClick()
        ui.onNodeWithTag("creative.input").assertExists()
    }
    @Test fun saveActualVectorAtBothThemeColors(){
        ui.setContent {
            Row(Modifier.testTag("proof")) {
                listOf(Color(0xFFF3F6F0) to Color(0xFF41644D), Color(0xFF221E30) to Color(0xFFCCBEF1)).forEach { (surface,ink)->
                    Box(Modifier.size(70.dp,56.dp).background(surface),contentAlignment=Alignment.Center){
                        Icon(painterResource(R.drawable.ic_plot_quote),"参考概要",Modifier.size(24.dp),tint=ink)
                    }
                }
            }
        }
        val bitmap=ui.onNodeWithTag("proof").captureToImage().asAndroidBitmap()
        val file=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"plot-quote-proof.png")
        file.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)) }
        assertTrue(file.length()>100)
    }
}
