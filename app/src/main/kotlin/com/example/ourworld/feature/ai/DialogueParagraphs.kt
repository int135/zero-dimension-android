package com.example.ourworld.feature.ai

/** Add only paragraph boundaries to unambiguous, paired direct speech in generated prose.
 * Never guess quotes into existence, alter wording or normalize old/user text. Stream ordinary
 * narrative immediately. Once a quote is seen, retain at most one bounded line for attribution.
 */
internal class DialogueParagraphs {
    private val before=StringBuilder()
    private val pending=StringBuilder()
    private val start=StringBuilder()
    private var skipLine=false
    private var firstVisible:Char?=null
    private var fence:Char?=null

    fun accept(chunk:String):String=buildString {
        for(c in chunk) {
            if(c=='\n') {
                append(flush())
                val mark=start.toString().trimStart().let { if(it.startsWith("\u0060\u0060\u0060")) '\u0060' else if(it.startsWith("~~~")) '~' else null }
                if(mark!=null) fence=if(fence==mark) null else fence ?: mark
                before.clear();start.clear();skipLine=false;firstVisible=null
                append(c);continue
            }
            if(start.length<120) start.append(c)
            if(firstVisible==null && !c.isWhitespace()) firstVisible=c
            if(c in "{}\u0060" || firstVisible=='>' || fence!=null) skipLine=true
            if(skipLine) {
                if(pending.isNotEmpty()) {append(pending);pending.clear()}
                append(c)
            } else if(c=='“' || pending.isNotEmpty()) {
                pending.append(c)
                if(pending.length>8192) {append(pending);pending.clear();skipLine=true}
            } else {
                append(c);before.append(c)
                if(before.length>140) before.delete(0,70)
            }
        }
    }

    fun finish():String=flush()

    private fun flush():String {
        if(pending.isEmpty()) return ""
        val prefix=before.toString()
        val text=prefix+pending.toString()
        val src=pending.toString();pending.clear()
        if(skipLine || text.contains("\u0060") || text.contains('{') || text.contains('}') ||
            text.trimStart().startsWith("~~~") || CODE_LINE.containsMatchIn(text)) return src
        val spans=mutableListOf<IntRange>()
        var open=-1;var depth=0
        for(i in text.indices) when(text[i]){
            '“' -> {if(depth++==0) open=i}
            '”' -> {if(depth>0 && --depth==0) spans.add(open..i)}
        }
        if(spans.isEmpty()) return src
        val speech=BooleanArray(spans.size)
        for((i,span) in spans.withIndex()){
            val prev=text.substring(maxOf(0,span.first-50),span.first)
            val after=text.substring(span.last+1,minOf(text.length,span.last+1+45))
            val sentence=text[span.last-1] in "。？！!?…"
            speech[i]=BEFORE.containsMatchIn(prev) || AFTER.containsMatchIn(after) ||
                (sentence && ACTION_INTRO.containsMatchIn(prev) && !NOT_SPEECH.containsMatchIn(prev.substringAfterLast('。')))
        }
        for(i in 0 until spans.lastIndex){
            val a=spans[i];val b=spans[i+1]
            val gap=b.first-a.last-1
            val attribution=if(gap in 2..80) text.substring(a.last+1,b.first) else ""
            val tagged=MIDDLE.matches(attribution) || ((speech[i] || spokenAction(attribution)) &&
                MIDDLE_CLAUSE.matches(attribution) && !NOT_SPEECH.containsMatchIn(attribution))
            if(gap in 2..80 && text[a.last-1] in "，,。？！!?…；;" &&
                text[b.last-1] in "，,。？！!?…" && tagged){
                speech[i]=true;speech[i+1]=true
            }
        }
        val cuts=sortedSetOf<Int>()
        for((i,span) in spans.withIndex()) if(speech[i]) {
            if(text.take(span.first).any{!it.isWhitespace()}) cuts.add(span.first)
            if(text.substring(span.last+1).any{!it.isWhitespace()}) {
                var at=span.last+1
                while(at<text.length && text[at] in "，,。；;：:！？!?") at++
                if(text.substring(at).any{!it.isWhitespace()}) cuts.add(at)
            }
        }
        if(cuts.isEmpty()) return src
        return buildString {
            for(i in prefix.length until text.length){
                if(i in cuts) append("\n\n")
                append(text[i])
            }
        }
    }
    private companion object {
        val CODE_LINE=Regex("""^\s*(?:val |var |fun |let |const |print(?:ln)?\(|System\.|//|/\*|#|<[\w/])""")
        val NOT_SPEECH=Regex("写着|写下|写道|写到|写上|写了|写出|记下|记着|写的是|题为|标注|标签|书名|词语|术语|文字|屏幕|显示|提示|牌上|心想|心里想|暗想|想到|心道|念头|代码|注释|示例")
        val HUMAN_ACTION=Regex("想了想|眼睛一亮|点(?:了点|点)?头|摇(?:了摇|摇)?头|笑|抬头|歪(?:了歪)?头|站起身|伸出手|握住|摆(?:了摆)?手|看(?:向|着)|低(?:下|了)?头|抿(?:了抿)?唇|眨(?:了眨)?眼|耸(?:了耸)?肩")
        val ACTION_INTRO=Regex("""(?:^|[。！？])\s*(?:我|他|她|[\p{IsHan}]{2,4})(?=[^。！？]{0,70}[：:]\s*$)[^。！？]*?"""+"(?:"+HUMAN_ACTION.pattern+")"+"""[^。！？]*[：:]\s*$""")
        val MIDDLE_CLAUSE=Regex("""\s*(?:我|他|她|[\p{IsHan}]{2,4})[^。！？“”]{0,75}[，,：:]\s*""")
        fun spokenAction(clause:String)=HUMAN_ACTION.containsMatchIn(clause)
        val verb="(?:说(?:道|着)?|问(?:道|了句)?|答(?:道)?|回(?:答|道|应)(?:道)?|表示|提议(?:道)?|补充(?:道)?|喊(?:道)?|唤(?:道)?|解释(?:道)?|叮嘱(?:道)?|提醒(?:道)?|低语(?:道)?|嘀咕(?:道)?|嘟囔(?:道)?|开口(?:道)?)"
        val BEFORE=Regex(verb+"""[：:，,]\s*$""")
        val AFTER=Regex("""^\s*[,，]?\s*(?:我|她|他|[\p{IsHan}]{2,6})[\p{IsHan}]{0,16}?"""+verb+"""(?=[，,。.!！?？：:]|$)""")
        val MIDDLE=Regex("""\s*(?:我|她|他|[\p{IsHan}]{2,6})[\p{IsHan}]{0,18}?(?:"""+verb+"""|点(?:了点)?头|摇(?:了摇)?头|笑(?:了笑)?)\s*[，,：:]\s*""")
    }
}
