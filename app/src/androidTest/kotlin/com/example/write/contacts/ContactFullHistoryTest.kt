package com.example.write.contacts

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.feature.ai.CreativeStore
import com.example.ourworld.feature.ai.estimateCreativeTokens
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Real SQLite reads and actual model request assembly. No external API or user's database. */
class ContactFullHistoryTest {
    @Test fun allDirectTurnsAndLegacyProfileStayCompleteButOtherRecipientsRemainPrivate() = runBlocking {
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val nonce=UUID.randomUUID().toString()
        val dir=File(base.cacheDir,"contact-full-history-"+nonce).also{check(it.mkdir())}
        val isolated=object:ContextWrapper(base) {
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(n:String,m:Int)=base.getSharedPreferences("contact-full-"+nonce+n,m)
        }
        val store=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}.newInstance(isolated)
        try {
            val first=store.copies().first().id
            val second=store.createChapterCopy("隔离副本")
            val hero=requireNotNull(store.saveCharacter(first,null,"甲","正常角色"))
            val peer=requireNotNull(store.saveCharacter(first,null,"乙","同副本其他角色"))
            val foreign=requireNotNull(store.saveCharacter(second,null,"甲","另一副本同名角色"))
            // Pre-existing legacy content is still legal to read, even if it cannot be saved anew.
            val profile="旧角色完整设定首。"+"长设定。".repeat(240)+"旧角色完整设定尾。"
            store.writableDatabase.execSQL("UPDATE creative_characters SET profile=? WHERE id=?",arrayOf(profile,hero.id))
            val db=ContactDatabase(store)
            val key=ContactKey(first,hero.id)
            val sent=(1..17).map { i ->
                ContactTurn("req-$i","第${i}轮用户首。"+"问题。".repeat(100)+"第${i}轮用户尾。","第${i}轮回复首。"+"完整回应。".repeat(160)+"第${i}轮回复尾。")
            }
            fun post(k:ContactKey,t:ContactTurn) { db.accept(k,db.prepare(k,t.id),t) }
            sent.forEach { post(key,it) }
            post(ContactKey(first,peer.id),ContactTurn("peer","另一角色私密提问","另一角色私密答案"))
            post(ContactKey(second,foreign.id),ContactTurn("foreign","另一副本私密提问","另一副本私密答案"))
            val context=db.prepare(key,"next")
            assertEquals(sent,context.recent)
            val current="本次原始用户输入。".repeat(500)
            val messages=privateMessages(context,current,3300)
            assertEquals(36,messages.size)
            assertEquals(sent.flatMap{listOf(it.userText,it.reply)},messages.drop(1).dropLast(1).map{it.text})
            assertEquals(current,messages.last().text)
            assertTrue(messages.first().text.contains(profile))
            val wire=messages.joinToString("\n"){it.text}
            assertTrue(estimateCreativeTokens(wire)>3300)
            assertFalse("另一角色私密" in wire || "另一副本私密" in wire || "另一副本同名角色" in wire)
        } finally { store.close() }
    }
}
