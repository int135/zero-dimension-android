package com.example.ourworld.feature.ai.state

import android.util.JsonReader
import android.util.JsonToken
import com.example.ourworld.core.data.ApiError
import java.io.StringReader
import java.util.regex.Pattern

/** Memory-off quick continuation normally yields plain prose. An unsolicited leading app envelope
 * is exceptional: withhold it until its exact shape is known. Other JSON or fenced examples are
 * ordinary text. This class never returns changes and is never called on user messages. */
internal class QuickNarrativeOutput(private val legacy:Boolean=false) {
    private val orphan=OrphanStateTail(lineObjects=legacy,repeatedEnvelope=legacy)
    private var packet:StringBuilder?=StringBuilder()
    private var candidate=false
    private var ended=false

    fun accept(delta:String):String {
        val buffer=packet ?: return orphan.accept(delta)
        if (delta.length>1_048_576-buffer.length) throw ApiError(413,"回复超过本机单行存储容量")
        buffer.append(delta)
        if(!candidate) {
            val m=HEADER.matcher(buffer)
            val fenced=FENCED_HEADER.matcher(buffer)
            if(m.lookingAt() || legacy && fenced.lookingAt()) candidate=true
            else if((!m.hitEnd() && (!legacy || !fenced.hitEnd())) || buffer.length>256) {
                packet=null;return orphan.accept(buffer.toString())
            }
        }
        return ""
    }

    fun finish(interrupted:Boolean=false):String {
        if(ended) return ""
        ended=true
        val raw=packet?.toString()
        return if(raw==null) orphan.finish().literal
            else envelopeBody(raw) ?: (if(interrupted) partialFirstReply(raw) else null)
                ?: (orphan.accept(raw)+orphan.finish().literal)
    }

    // A broken transfer can end *inside* the initial reply string, before a state member ever
    // appears. Only recover this special case on abnormal termination; a complete JSON example,
    // a different member or trailing ordinary text stays literal.
    private fun partialFirstReply(raw:String):String? {
        val h=FIRST_REPLY.find(raw) ?: return null
        var escape=false
        for(i in h.range.last+1 until raw.length) {
            val c=raw[i]
            if(escape) escape=false else if(c=='\\') escape=true else if(c=='"') {
                val rest=raw.substring(i+1).trim()
                if(rest.isNotEmpty()) {
                    if(!rest.startsWith(',')) return null
                    val key=rest.substring(1).trim()
                    val prefix=listOf("\"stateChanges\":","\"state_changes\":")
                    if(prefix.none{it.startsWith(key.filterNot(Char::isWhitespace))}) return null
                }
                break
            }
        }
        return JsonReplyPreview().accept(raw.trimStart())
    }

    private fun envelopeBody(raw:String):String? {
        if(!candidate) return null
        var body:String?=null
        var state=false
        var objectClosed=false
        val text=if(legacy && raw.trimStart().startsWith("```")) {
            val matched=FENCED_BODY.matchEntire(raw.trim())
            matched?.groupValues?.get(1) ?: FENCE_OPEN.replaceFirst(raw.trimStart(),"")
        } else raw
        return try {
            JsonReader(StringReader(text)).use { r ->
                r.isLenient=false;r.beginObject()
                while(r.hasNext()) when(r.nextName()) {
                    "reply" -> {if(body!=null || r.peek()!=JsonToken.STRING) return null; body=r.nextString()}
                    "stateChanges","state_changes" -> {
                        if(state || r.peek()!=JsonToken.BEGIN_ARRAY) return null
                        state=true;r.skipValue()
                    }
                    else -> return null
                }
                r.endObject();objectClosed=true
                if(!state || r.peek()!=JsonToken.END_DOCUMENT) null else body ?: if(legacy) "" else null
            }
        } catch (_:Exception) {
            // Only salvage a complete reply whose following reserved array has already started.
            if(state && !objectClosed) body ?: if(legacy) "" else null else null
        }
    }

    companion object {
        private val FIRST_REPLY=Regex("""^\s*\{\s*"reply"\s*:\s*""" + '"')
        private val FENCED_BODY=Regex("(?is)^"+Regex.escape("```")+"(?:json)?[ \\t]*\\r?\\n(.*)\\r?\\n"+Regex.escape("```")+"$")
        private val FENCE_OPEN=Regex("^"+Regex.escape("```")+"(?:json)?[ \\t]*\\r?\\n",RegexOption.IGNORE_CASE)
        private val FENCED_HEADER=Pattern.compile("\\s*"+Pattern.quote("```")+"(?:json)?[ \\t]*\\r?\\n"+"""\s*\{\s*"(?:reply|stateChanges|state_changes)"\s*:""")
        private val HEADER=Pattern.compile("""^\s*\{\s*"(?:reply|stateChanges|state_changes)"\s*:""")
    }
}
