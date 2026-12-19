package com.example.write.world

import androidx.test.platform.app.InstrumentationRegistry
import android.content.Context
import com.example.ourworld.feature.ai.*
import com.example.ourworld.core.data.LocalModelClient
import com.example.write.localai.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.*
import org.junit.Test

// 只对独立模拟器开放的本机推理测试。信任临时证书，禁止访问其他地址。
class RealMemoryProbe {
    @Test fun exercise() { run1(); run2(); run3(); run4() }
    private fun run1() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val trace=File(app.cacheDir,"liveB1.jsonl").also { it.writeText("") }
        val cert=File(app.cacheDir,"probe.crt").inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val ks=KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null);setCertificateEntry("local",cert) }
        val trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(ks)}
        val tls=SSLContext.getInstance("TLS").apply{init(null,trust.trustManagers,null)}
        val api=ApiChat { url ->
            check(url.host=="127.0.0.1" && url.port==18332)
            (url.openConnection() as HttpsURLConnection).apply{sslSocketFactory=tls.socketFactory}
        }
        val model=LocalModelClient(app,AiProfile(address="https://127.0.0.1:18332/v1",model="write-qwen",enabled=true,hasKey=true),api){_,_->"local"}
        val store=CreativeStore.get(app)
        val old=store.selected()
        val quiz="小林，请只用一句话说清你现在穿的是什么、之前吃了什么、手头正在做什么。没有依据的说不知道，不要猜。"
        val steps=listOf(
            "在展览馆的工作间。小林穿着湖蓝色风衣。小林吃了桂花糕。小林正在修理八音盒。小雨穿着白衬衫。小雨吃了草莓。只让小林说一句简短的话。",
            "小林换上了橙色马甲。小林正在给木马涂漆。让小林简短回应。",
            "远处传来两声钟响。小林只说听到几声，保持手里的事情。",
            "窗外飞过一只喜鹊。小林用一句话形容鸟叫，不停下手里的活。",
            "远方有人弹琴。小林只说一句对曲子的感想，其他情况不变。",
            "楼上传来脚步声。小林只用四个字形容声音，继续手头的事。",
            "墙上有个红色的圆形标记。小林只说它像什么。其他情况不变。",
            "让小林只回答我的问题，不改变现状。",
            "小林只说一句早上好。",
            "让小林只回答我的问题，没依据的不要编造。",
            "让小林只回答我的问题，没依据的不要编造。",
            "小林穿着紫色卫衣。小林吃了菠萝。小林正在拼图。小林只说一句简短的话。",
            "让小林只回答我的问题，不改变现状。"
        )
        for (mode in listOf("creative","world")) {
            val id=store.createAndSelect("独立模型测试"+mode,false)
            try {
                store.setAutoOverview(id,false)
                val lin=store.saveCharacter(id,null,"小林","展览馆工作人员，话很简短。")!!
                val yu=store.saveCharacter(id,null,"小雨","展览馆工作人员，安静。")!!
                val copy=store.copies().single{it.id==id}
                val creative=CreativeRepository(store,model,copy)
                val world=WorldRepository(WorldDatabase(store)) { object: WorldModel {
                    override val online=true
                    override suspend fun complete(request:WorldRequest):String {
                        val answer=StringBuilder()
                        var reason=""
                        model.reply(request.messages,maxOutputTokens=1500,jsonOutput=true,onFinishReason={reason=it}).collect{answer.append(it)}
                        check(reason=="stop")
                        return answer.toString()
                    }
                } }
                var thread:String?=null
                suspend fun active()=requireNotNull(world.load().active)
                suspend fun snapshot():JSONObject {
                    val state=JSONObject()
                    if (mode=="creative") {
                        store.storyState(id,thread,false).owners.forEach{state.put(it.name,JSONObject(it.snapshot.json))}
                    } else {
                        val now=active()
                        for(r in listOf(lin,yu))state.put(r.name,JSONObject(now.currentState(r.id)))
                    }
                    return state
                }
                for ((index,scene) in steps.withIndex()){
                    val n=index+1
                    if(n==11) {if(mode=="creative") thread=null else world.createConversation(id,"新会话")}
                    if(n in setOf(1,9,10,11)){
                        if(mode=="world")world.toggleMemory(active())
                        else if(n!=11)store.setStateEnabled(id,n!=9)
                    }
                    val row=JSONObject().put("mode",mode).put("round",n).put("before",snapshot())
                    val dialogue=if(n in setOf(8,10,11,13))quiz else ""
                    try {
                        if(mode=="creative"){
                            val input=CreativeInput(true,scene,dialogue)
                            val answer=StringBuilder()
                            creative.ask(input.message(),thread,input){row.put("problem",it)}.collect { e->
                                if(e.has("threadId"))thread=e.getString("threadId")
                                answer.append(e.optString("delta"))
                                if(e.has("error"))row.put("error",e.getString("error"))
                            }
                            row.put("reply",answer.toString())
                        }else{
                            val saved=world.sendSplit(id,WorldInput(scene,dialogue),target="小林")
                            row.put("reply",saved.active!!.localTurns.last().replies.joinToString { it.name+it.text })
                        }
                    }catch(e:Exception) {row.put("error",e.stackTraceToString().take(600))}
                    row.put("after",snapshot())
                    trace.appendText(row.toString()+"\n")
                    if(n==1 && row.has("error"))error(row.toString())
                }
            }finally{store.select(old);store.removeCopy(id)}
        }
    }

    private fun run2() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val trace=File(app.cacheDir,"liveB2.jsonl").also { it.writeText("") }
        val cert=File(app.cacheDir,"probe.crt").inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val ks=KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null);setCertificateEntry("local",cert) }
        val trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(ks)}
        val tls=SSLContext.getInstance("TLS").apply{init(null,trust.trustManagers,null)}
        val api=ApiChat { url ->
            check(url.host=="127.0.0.1" && url.port==18332)
            (url.openConnection() as HttpsURLConnection).apply{sslSocketFactory=tls.socketFactory}
        }
        val model=LocalModelClient(app,AiProfile(address="https://127.0.0.1:18332/v1",model="write-qwen",enabled=true,hasKey=true),api){_,_->"local"}
        val store=CreativeStore.get(app)
        val old=store.selected()
        val quiz="小林，请只用一句话说清你现在穿的是什么、之前吃了什么、手头正在做什么。没有依据的说不知道，不要猜。"
        val steps=listOf(
            "小林穿着薄荷绿毛衣。小林吃了红豆包。小林正在缝风筝。小雨穿着棕色夹克。小雨吃了寿司。小雨正在刻印章。请简短描述这一幕。",
            "小林换上了藏青色围裙。小林正在给纸鸢画眼睛。小雨仍在原处。用一句话描写小林。",
            "窗边风铃响了两声。小林简短回应。",
            "外面下着小雨。只说雨声。",
            "收音机响了一下。用一句话写出听到的声音。",
            "窗外升起一枚烟花。小林评论一句。",
            "风停了。用一句话写窗外的景色。两人的状态不变。",
            "小林结合已知情况回答我的问题，没依据就说不知道。",
            "只让小雨回答我的问题，没依据就说不知道。",
            "小林结合已知情况回答我的问题，没依据就说不知道。",
            "小林结合已知情况回答我的问题，没依据就说不知道。",
            "小林穿着格子衬衣。小林吃了芒果。小林正在弹吉他。简短描述这一幕。",
            "小林结合已知情况回答我的问题，没依据就说不知道。"
        )
        for (mode in listOf("creative","world")) {
            val id=store.createAndSelect("独立模型测试"+mode,false)
            try {
                store.setAutoOverview(id,false)
                val lin=store.saveCharacter(id,null,"小林","展览馆工作人员，话很简短。")!!
                val yu=store.saveCharacter(id,null,"小雨","展览馆工作人员，安静。")!!
                val copy=store.copies().single{it.id==id}
                val creative=CreativeRepository(store,model,copy)
                val world=WorldRepository(WorldDatabase(store)) { object: WorldModel {
                    override val online=true
                    override suspend fun complete(request:WorldRequest):String {
                        val answer=StringBuilder()
                        var reason=""
                        model.reply(request.messages,maxOutputTokens=1500,jsonOutput=true,onFinishReason={reason=it}).collect{answer.append(it)}
                        check(reason=="stop")
                        return answer.toString()
                    }
                } }
                var thread:String?=null
                suspend fun active()=requireNotNull(world.load().active)
                suspend fun snapshot():JSONObject {
                    val state=JSONObject()
                    if (mode=="creative") {
                        store.storyState(id,thread,false).owners.forEach{state.put(it.name,JSONObject(it.snapshot.json))}
                    } else {
                        val now=active()
                        for(r in listOf(lin,yu))state.put(r.name,JSONObject(now.currentState(r.id)))
                    }
                    return state
                }
                for ((index,baseScene) in steps.withIndex()){
                    val n=index+1
                    val extra=if(mode=="creative" && n in 3..7) (1..27).joinToString("") { i ->
                        "第${n}展区的${i}号展台上有一幅风景画，画的是第${i}条小径旁的松树与石桥。"
                    } else ""
                    val scene=extra+baseScene
                    if(n==11) {if(mode=="creative") thread=null else world.createConversation(id,"新会话")}
                    if(n==10){
                        if(mode=="creative")store.setStateEnabled(id,false) else world.toggleMemory(active())
                        check(snapshot().toString().let { "围裙" !in it && "红豆" !in it && "纸鸢" !in it })
                    }
                    if(n in setOf(1,10,11)){
                        if(mode=="world")world.toggleMemory(active())
                        else if(n!=11)store.setStateEnabled(id,n!=9)
                    }
                    val row=JSONObject().put("status", if(mode=="creative")store.stateEnabled(id) else active().memoryEnabled).put("mode",mode).put("round",n).put("before",snapshot())
                    val dialogue=if(n==9) quiz.replace("小林","小雨") else if(n in setOf(8,10,11,13))quiz else ""
                    try {
                        if(mode=="creative"){
                            val input=CreativeInput(true,scene,dialogue)
                            val answer=StringBuilder()
                            creative.ask(input.message(),thread,input){row.put("problem",it)}.collect { e->
                                if(e.has("threadId"))thread=e.getString("threadId")
                                answer.append(e.optString("delta"))
                                if(e.has("error"))row.put("error",e.getString("error"))
                            }
                            row.put("reply",answer.toString())
                        }else{
                            val saved=world.sendSplit(id,WorldInput(scene,dialogue),target=null)
                            row.put("reply",saved.active!!.localTurns.last().replies.joinToString { it.name+it.text })
                        }
                    }catch(e:Exception) {row.put("error",e.stackTraceToString().take(600))}
                    row.put("after",snapshot())
                    trace.appendText(row.toString()+"\n")
                    
                }
            }finally{store.select(old);store.removeCopy(id)}
        }
    }

    private fun run3() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val trace=File(app.cacheDir,"liveB3.jsonl").also { it.writeText("") }
        val cert=File(app.cacheDir,"probe.crt").inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val ks=KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null);setCertificateEntry("local",cert) }
        val trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(ks)}
        val tls=SSLContext.getInstance("TLS").apply{init(null,trust.trustManagers,null)}
        val api=ApiChat { url ->
            check(url.host=="127.0.0.1" && url.port==18332)
            (url.openConnection() as HttpsURLConnection).apply{sslSocketFactory=tls.socketFactory}
        }
        val model=LocalModelClient(app,AiProfile(address="https://127.0.0.1:18332/v1",model="write-qwen",enabled=true,hasKey=true),api){_,_->"local"}
        val store=CreativeStore.get(app)
        val old=store.selected()
        val quiz="小林，请只用一句话说清你现在穿的是什么、之前吃了什么、手头正在做什么。没有依据的说不知道，不要猜。"
        val steps=listOf(
            "小林穿着墨绿卫衣。小林吃了山楂糖。小林正在折纸船。小林只说一句你好。",
            "小林继续手里的事。请用一句话回答。",
            "小林继续手里的事。请用一句话回答。",
            "小林换上了黄色雨衣。小林吃了桃子。小林正在剪窗花。简单回应。",
            "请小林简短回答。",
            "请小林简短回答。",
            "请小林简短回答。"
        )
        for (mode in listOf("creative","world")) {
            val id=store.createAndSelect("独立模型测试"+mode,false)
            try {
                store.setAutoOverview(id,false)
                val lin=store.saveCharacter(id,null,"小林","展览馆工作人员，话很简短。")!!
                val yu=store.saveCharacter(id,null,"小雨","展览馆工作人员，安静。")!!
                val copy=store.copies().single{it.id==id}
                val creative=CreativeRepository(store,model,copy)
                val world=WorldRepository(WorldDatabase(store)) { object: WorldModel {
                    override val online=true
                    override suspend fun complete(request:WorldRequest):String {
                        val answer=StringBuilder()
                        var reason=""
                        model.reply(request.messages,maxOutputTokens=1500,jsonOutput=true,onFinishReason={reason=it}).collect{answer.append(it)}
                        check(reason=="stop")
                        return answer.toString()
                    }
                } }
                var thread:String?=null
                suspend fun active()=requireNotNull(world.load().active)
                suspend fun snapshot():JSONObject {
                    val state=JSONObject()
                    if (mode=="creative") {
                        store.storyState(id,thread,false).owners.forEach{state.put(it.name,JSONObject(it.snapshot.json))}
                    } else {
                        val now=active()
                        for(r in listOf(lin,yu))state.put(r.name,JSONObject(now.currentState(r.id)))
                    }
                    return state
                }
                for ((index,scene) in steps.withIndex()){
                    val n=index+1
                    if(n==7) {if(mode=="creative") thread=null else world.createConversation(id,"新会话")}
                    if(n==3 || n==6) {
                        if(mode=="creative")store.setStateEnabled(id,false) else world.toggleMemory(active())
                        trace.appendText(JSONObject().put("mode",mode).put("round",n*10).put("closed",snapshot()).toString()+"\n")
                    }
                    if(n in setOf(1,3,6,7)){
                        if(mode=="world")world.toggleMemory(active())
                        else if(n!=7)store.setStateEnabled(id,n!=9)
                    }
                    val row=JSONObject().put("mode",mode).put("round",n).put("before",snapshot())
                    val dialogue=if(n in setOf(2,3,5,6,7))quiz else ""
                    try {
                        if(mode=="creative"){
                            val input=CreativeInput(true,scene,dialogue)
                            val answer=StringBuilder()
                            creative.ask(input.message(),thread,input){row.put("problem",it)}.collect { e->
                                if(e.has("threadId"))thread=e.getString("threadId")
                                answer.append(e.optString("delta"))
                                if(e.has("error"))row.put("error",e.getString("error"))
                            }
                            row.put("reply",answer.toString())
                        }else{
                            val saved=world.sendSplit(id,WorldInput(scene,dialogue),target="小林")
                            row.put("reply",saved.active!!.localTurns.last().replies.joinToString { it.name+it.text })
                        }
                    }catch(e:Exception) {row.put("error",e.stackTraceToString().take(600))}
                    row.put("after",snapshot())
                    trace.appendText(row.toString()+"\n")
                    
                }
            }finally{store.select(old);store.removeCopy(id)}
        }
    }

    private fun run4() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val trace=File(app.cacheDir,"liveB4.jsonl").also { it.writeText("") }
        val cert=File(app.cacheDir,"probe.crt").inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val ks=KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null);setCertificateEntry("local",cert) }
        val trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(ks)}
        val tls=SSLContext.getInstance("TLS").apply{init(null,trust.trustManagers,null)}
        val api=ApiChat { url ->
            check(url.host=="127.0.0.1" && url.port==18332)
            (url.openConnection() as HttpsURLConnection).apply{sslSocketFactory=tls.socketFactory}
        }
        val model=LocalModelClient(app,AiProfile(address="https://127.0.0.1:18332/v1",model="write-qwen",enabled=true,hasKey=true),api){_,_->"local"}
        val store=CreativeStore.get(app)
        val old=store.selected()
        val quiz="小林，请只用一句话说清你现在穿的是什么、之前吃了什么、手头正在做什么。没有依据的说不知道，不要猜。"
        val steps=listOf(
            "今天是周末。小林身穿灰色大衣，喝了柠檬茶，正在包礼物。小雨穿着黄色毛衣，吃了蛋挞，正在写贺卡。各说一句话。",
            "小林吃了芝麻饼。小林换上了海蓝色衬衫。小林正在系丝带。用一句话回应。",
            "门口的留声机传来一段圆舞曲，聊聊这首曲子。",
            "窗外有鸽子飞过。不要更改现状，随意说一句。",
            "让小林回答。",
            "让小雨回答。",
            "新的一幕开始，远处有一扇门。简单描写灯光。",
            "说说刚才看见的东西。",
            "让小林回答。",
            "小林穿着马面裙。小林吃了小笼包。小林正在拍照。继续简单回应。",
            "请小林回答。"
        )
        for (mode in listOf("creative","world")) {
            val id=store.createAndSelect("独立模型测试"+mode,true)
            try {
                store.setAutoOverview(id,false)
                val lin=store.saveCharacter(id,null,"小林","展览馆工作人员，话很简短。")!!
                val yu=store.saveCharacter(id,null,"小雨","展览馆工作人员，安静。")!!
                val copy=store.copies().single{it.id==id}
                val creative=CreativeRepository(store,model,copy)
                val world=WorldRepository(WorldDatabase(store)) { object: WorldModel {
                    override val online=true
                    override suspend fun complete(request:WorldRequest):String {
                        val answer=StringBuilder()
                        var reason=""
                        model.reply(request.messages,maxOutputTokens=1500,jsonOutput=true,onFinishReason={reason=it}).collect{answer.append(it)}
                        check(reason=="stop")
                        return answer.toString()
                    }
                } }
                var thread:String?=null
                suspend fun active()=requireNotNull(world.load().active)
                suspend fun snapshot():JSONObject {
                    val state=JSONObject()
                    if (mode=="creative") {
                        store.storyState(id,thread,false).owners.forEach{state.put(it.name,JSONObject(it.snapshot.json))}
                    } else {
                        val now=active()
                        for(r in listOf(lin,yu))state.put(r.name,JSONObject(now.currentState(r.id)))
                    }
                    return state
                }
                for ((index,scene) in steps.withIndex()){
                    val n=index+1
                    if(n==7){if(mode=="creative")store.setStateEnabled(id,false) else world.toggleMemory(active())}
                    if(n in setOf(1,7)){
                        if(mode=="world")world.toggleMemory(active())
                        else if(n!=11)store.setStateEnabled(id,n!=9)
                    }
                    val row=JSONObject().put("mode",mode).put("round",n).put("before",snapshot())
                    val dialogue=when(n){5,9,11->"小林，你穿了啥，吃了啥，在干嘛？";6->"小雨，你刚才吃了什么，穿着什么，正在干嘛？";else->""}
                    try {
                        if(mode=="creative"){
                            val input=CreativeInput(true,scene,dialogue)
                            val answer=StringBuilder()
                            creative.ask(input.message(),thread,input){row.put("problem",it)}.collect { e->
                                if(e.has("threadId"))thread=e.getString("threadId")
                                answer.append(e.optString("delta"))
                                if(e.has("error"))row.put("error",e.getString("error"))
                            }
                            row.put("reply",answer.toString())
                        }else{
                            val saved=world.sendSplit(id,WorldInput(scene,dialogue),target=null)
                            row.put("reply",saved.active!!.localTurns.last().replies.joinToString { it.name+it.text })
                        }
                    }catch(e:Exception) {row.put("error",e.stackTraceToString().take(600))}
                    row.put("after",snapshot())
                    trace.appendText(row.toString()+"\n")
                    
                }
            }finally{store.select(old);store.removeCopy(id)}
        }
    }

}
