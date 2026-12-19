package com.example.ourworld.feature.ai.state

// 只流式展示作为首个属性的 reply 字符串。完整 JSON 仍由状态解析器校验。
internal class JsonReplyPreview {
    private val header = StringBuilder()
    private val shown = StringBuilder()
    private var inReply = false
    private var finished = false
    private var escape = false
    private var hexRemaining = 0
    private var hexValue = 0
    private var highSurrogate: Char? = null

    fun accept(chunk: String): String {
        if (finished) return ""
        val part = if (inReply) chunk else {
            header.append(chunk)
            val match = REPLY_HEADER.find(header)
            if (match == null) {
                if (header.length > 256) { finished = true; header.clear() }
                return ""
            }
            inReply = true
            header.substring(match.range.last + 1).also { header.clear() }
        }

        val from = shown.length
        for (ch in part) {
            if (hexRemaining > 0) {
                val digit = ch.digitToIntOrNull(16)
                if (digit == null) { finished = true; break }
                hexValue = hexValue * 16 + digit
                if (--hexRemaining == 0) emitChar(hexValue.toChar())
            } else if (escape) {
                escape = false
                when (ch) {
                    'u' -> { hexValue = 0; hexRemaining = 4 }
                    '"', '\\', '/' -> emitChar(ch)
                    'b' -> emitChar('\b')
                    'f' -> emitChar('\u000c')
                    'n' -> emitChar('\n')
                    'r' -> emitChar('\r')
                    't' -> emitChar('\t')
                    else -> { finished = true; break }
                }
            } else when (ch) {
                '\\' -> escape = true
                '"' -> { finished = true; break }
                else -> {
                    if (ch < ' ') { finished = true; break }
                    emitChar(ch)
                }
            }
        }
        return shown.substring(from)
    }

    fun remaining(reply: String): String? =
        if (reply.startsWith(shown)) reply.substring(shown.length) else null

    private fun emitChar(ch: Char) {
        highSurrogate?.let(shown::append)
        highSurrogate = if (ch.isHighSurrogate()) ch else null
        if (highSurrogate == null) shown.append(ch)
    }

    private companion object {
        val REPLY_HEADER = Regex("""^\{\s*"reply"\s*:\s*""" + '"')
    }
}
