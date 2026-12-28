package com.example.ourworld.feature.ai.state

import java.util.regex.Pattern

/**
 * Some continuations start as plain prose (no opening {"reply":"), then end with the
 * *closing* reply delimiter and a stateChanges member. Keep only that prospective suffix
 * until EOF: never publish protocol deltas or invent a state update from a partial array.
 * Real JSON/code literals are not inspected. This runs only on model output.
 */
internal class OrphanStateTail(private val lineObjects:Boolean=true, repeatedEnvelope:Boolean=false) {
    private val marker = Pattern.compile("\"[ \\t\\r\\n]{0,48},[ \\t\\r\\n]{0,48}\"state(?:Changes|_changes)\"[ \\t\\r\\n]{0,48}:[ \\t\\r\\n]{0,48}\\[")
    private val lineMarker=Pattern.compile("\\n[ \\t\\r]{0,48}\\{[ \\t\\r\\n]{0,48}\"state(?:Changes|_changes)\"[ \\t\\r\\n]{0,48}:[ \\t\\r\\n]{0,48}\\[")
    // Enabled only for planned mainline prose. A terminal reply must echo the already emitted text.
    private val repeatMarker=if(repeatedEnvelope) Pattern.compile("\\n[ \\t\\r\\n]{0,48}\\{[ \\t\\r\\n]{0,48}\\\"reply\\\"[ \\t\\r\\n]{0,48}:") else null
    private val published=if(repeatedEnvelope) StringBuilder() else null
    private var repeatPacket=false
    private var pending = ""
    private var packet: StringBuilder? = null
    private var tooLong = false
    private var braceDepth = 0
    private var quoted = false
    private var escaped = false
    private var ticks = 0
    private var code = 0
    fun accept(chunk: String): String = scan(chunk).also { published?.append(it) }

    private fun scan(chunk: String): String {
        if (tooLong) return ""
        packet?.let {
            if (chunk.length > 1_048_576 - it.length) { tooLong=true;packet=null } else it.append(chunk)
            return ""
        }
        val text = if (pending.isEmpty()) chunk else pending + chunk
        pending = ""
        for (i in text.indices) {
            val c=text[i]
            if (c=='\u0060') { ticks++;continue }
            if(ticks!=0) { if(code==0) code=ticks else if(ticks==code) code=0;ticks=0 }
            if(code!=0) continue
            if(braceDepth>0) {
                if(quoted) {
                    if(escaped) escaped=false else if(c=='\\') escaped=true else if(c=='"') quoted=false
                } else when(c) { '"'->quoted=true; '{'->braceDepth++; '}'->braceDepth-- }
                continue
            }
            if(c=='{') {braceDepth=1;continue}
            val patterns=when(c) {
                '"'->listOf(marker)
                '\n'->listOfNotNull(repeatMarker, lineMarker.takeIf{lineObjects})
                else->continue
            }
            var possible=false
            for(pattern in patterns) {
                val m=pattern.matcher(text).region(i,text.length)
                if(m.lookingAt()) {
                    repeatPacket=pattern==repeatMarker
                    if (text.length-i>1_048_576) tooLong=true else packet=StringBuilder(text.substring(i))
                    return text.substring(0,i)
                }
                if(m.hitEnd()) possible=true
            }
            if(possible) {pending=text.substring(i);return text.substring(0,i)}
        }
        return text
    }

    data class End(val literal:String="", val protocol:Boolean=false, val changes:List<StateChange>?=null)
    private var ended=false
    fun finish():End {
        if(ended) return End()
        ended=true
        return result()
    }
    private fun result():End {
        if(tooLong) return End(protocol=true)
        val raw=packet?.toString() ?: return if (pending.trim().matches(PARTIAL_KEY))
            End(protocol=true) else End(literal=pending)
        if(repeatPacket) return repeatedStateEnvelope(raw,published?.toString().orEmpty())
        val arrayStart=raw.indexOf('[')
        val array=raw.substring(arrayStart)
        val afterOpening=array.drop(1).trimStart()
        // Reject a bracketed word / quoted text masquerading as a reserved member, not a
        // known shape for an application record. If the array has not started, it is partial.
        if(afterOpening.isNotEmpty() && afterOpening[0]!='{' && afterOpening[0]!=']') return End(literal=raw)
        val close=arrayEnd(array)
        if(close>=0) {
            val after=array.substring(close+1).trim()
            if(after.isNotEmpty() && after!="}") {
                // The JSON-like text was followed by more ordinary prose, so it was not a terminal member.
                return End(literal=raw)
            }
            if(after=="}") {
                val changes=parseStateChanges(array.substring(0,close+1))
                return End(protocol=true,changes=changes)
            }
        }
        return End(protocol=true)
    }

    private fun arrayEnd(src:String):Int {
        var depth=0;var string=false;var escape=false
        for (i in src.indices) {
            val c=src[i]
            if(string) {if(escape) escape=false else if(c=='\\') escape=true else if(c=='"') string=false}
            else when(c) {'"'->string=true;'['->depth++;']'->{depth--;if(depth==0)return i}}
        }
        return -1
    }
    private companion object {
        val PARTIAL_KEY=Regex(""""\s*,\s*"state(?:Chang(?:e(?:s)?)?|_chang(?:e(?:s)?)?)"?\s*:?\s*""")
    }
}
