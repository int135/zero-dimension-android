package com.example.ourworld.feature.ai.state

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import java.io.StringReader

/**
 * A model may display prose first and then emit a complete reply envelope repeating that prose.
 * Only an exact echo of already received prose can be treated as protocol, not a literal example.
 */
internal fun repeatedStateEnvelope(raw: String, published: String): OrphanStateTail.End {
    val body=raw.trim()
    val expected=published.trim()
    if(expected.isEmpty()) return OrphanStateTail.End(literal=raw)
    var echoed:String?=null
    var closed=false
    val valid=runCatching {
        JsonReader(StringReader(body)).use { reader ->
            reader.isLenient=false
            reader.beginObject()
            val keys=mutableSetOf<String>()
            while(reader.hasNext()) {
                val key=reader.nextName()
                require(keys.add(key))
                when(key) {
                    "reply" -> { require(reader.peek()==JsonToken.STRING); echoed=reader.nextString() }
                    "stateChanges" -> { require(reader.peek()==JsonToken.BEGIN_ARRAY); reader.skipValue() }
                    else -> error("Unexpected property")
                }
            }
            reader.endObject()
            closed=true
            require(keys==setOf("reply","stateChanges") && reader.peek()==JsonToken.END_DOCUMENT)
        }
    }.isSuccess
    if(closed && !valid) return OrphanStateTail.End(literal=raw)
    if(echoed?.trim()==expected) {
        if(valid) {
            val array=runCatching{JSONObject(body).getJSONArray("stateChanges").toString()}.getOrNull()
            return OrphanStateTail.End(protocol=true,changes=array?.let(::parseStateChanges))
        }
        // A truncated exact echo is not body text and cannot produce state changes.
        return OrphanStateTail.End(protocol=true)
    }
    if(!valid && echoed==null) {
        // JsonReplyPreview decodes the initial reply string even while the JSON is incomplete.
        val partial=JsonReplyPreview().accept(body).trimStart()
        if(partial.length>=minOf(8,expected.length) && expected.startsWith(partial))
            return OrphanStateTail.End(protocol=true)
    }
    return OrphanStateTail.End(literal=raw)
}
