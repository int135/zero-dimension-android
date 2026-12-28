package com.example.ourworld.feature.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Only repair unescaped line-break tokens in prose summaries. Do not run on chat, source text,
 * user settings, or the JSON envelope itself; decode that normally first. Preserve explicitly
 * quoted/backticked literals, fenced examples, escaped backslashes and paths. */
internal fun normalizePlotSummary(text:String):String {
    if('\\' !in text) return text
    return buildString(text.length) {
        var i=0
        var ticks=0
        var tildeFence=false
        var quote:Char?=null
        while(i<text.length) {
            val c=text[i]
            if(c=='~' && ticks==0 && quote==null &&
                text.startsWith("~~~",i) && text.substring(text.lastIndexOf('\n',i-1)+1,i).isBlank()) {
                tildeFence=!tildeFence
                append("~~~");i+=3;continue
            }
            if(tildeFence) {append(c);i++;continue}
            val drivePath=i+2<text.length && c in "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz" &&
                text[i+1]==':' && text[i+2]=='\\'
            val uncPath=c=='\\' && text.startsWith("\\\\",i) && text.getOrNull(i+2)?.let{it.isLetterOrDigit()}==true &&
                text.indexOf('\\',i+2)>i+2
            if(quote==null && ticks==0 && (drivePath||uncPath)) {
                val start=i
                while(i<text.length && !text[i].isWhitespace() && text[i] !in "，。；！？、）】”")i++
                append(text,start,i);continue
            }
            if(c=='\u0060') {
                val start=i
                while(i<text.length && text[i]=='\u0060')i++
                val count=i-start
                if(quote==null) ticks=if(ticks==0) count else if(ticks==count) 0 else ticks
                append(text,start,i);continue
            }
            if(ticks==0) {
                if(quote==c) quote=null
                else if(quote==null) quote=when(c) { '“'->'”'; '「'->'」'; '『'->'』'; '"'->'"'; else->null }
            }
            if(c=='\\' && i+1<text.length && text[i+1]=='\\') {
                // An escaped slash is genuine literal spelling, not a newline marker.
                append(c).append(c);i+=2;continue
            }
            if(c=='\\' && ticks==0 && quote==null) {
                var end=i
                var count=0
                while(end<text.length) {
                    val size=when {
                        text.startsWith("\\r\\n",end)->4
                        text.startsWith("\\n",end)->2
                        else->0
                    }
                    if(size==0)break
                    end+=size;count++
                }
                if(count>0) {
                    val before=text.getOrNull(i-1)
                    val following=text.getOrNull(end)
                    val proseStart=before==null || before.isWhitespace() ||
                        Character.UnicodeScript.of(before.code)==Character.UnicodeScript.HAN || before in "。！？；，、】）》」”:.!?;)" && (before!=':' || i>=2 && Character.UnicodeScript.of(text[i-2].code)==Character.UnicodeScript.HAN)
                    val proseEnd=following==null || following.isWhitespace() ||
                        Character.UnicodeScript.of(following.code)==Character.UnicodeScript.HAN ||
                        following in "【（《「“#-*" || following.isDigit()
                    if(proseStart && proseEnd) {
                        repeat(count){ append('\n') }
                        i=end;continue
                    }
                }
            }
            append(c);i++
        }
    }
}

internal fun plotSummaryUsed(text:String):Int = if(text.isBlank()) 0 else estimateCreativeTokens(text)
internal fun plotSummaryNearLimit(used:Int,limit:Int):Boolean=used.toLong()*10>=limit.toLong()*9


// Queued only at a committed threshold crossing. A recomposition, reload, or further
// above-threshold updates cannot enqueue another notice for the same crossing.
internal data class PlotThresholdNotice(val key:String,val source:String,val used:Int,val scene:Boolean)
internal class PlotThresholdNotices {
    val pending=MutableStateFlow<List<PlotThresholdNotice>>(emptyList())
    fun saved(key:String,source:String,before:String,after:String,scene:Boolean=false) {
        val used=plotSummaryUsed(after)
        if(plotSummaryUsed(before)<=CHAPTER_TOKENS && used>CHAPTER_TOKENS) {
            val notice=PlotThresholdNotice(key,source,used,scene)
            pending.update { queue->if(queue.any{it.key==key})queue else queue+notice }
        }
    }
    fun acknowledge(notice:PlotThresholdNotice) {
        pending.update { queue->queue.filterNot{it==notice} }
    }
}
