package com.example.ourworld.core.data

/** A chat row may contain several text columns. Leave room in Android's cursor window for metadata.
 * This is an on-device storage guard in UTF-8 bytes, not a creative length or model token budget. */
internal const val CHAT_ROW_BYTES = 1024 * 1024
internal fun chatBytes(text: String): Int = text.toByteArray(Charsets.UTF_8).size
internal fun requireChatStorage(vararg fields: String) {
    if (fields.sumOf { it.length.toLong() } <= CHAT_ROW_BYTES / 3) return
    if (fields.sumOf { chatBytes(it).toLong() } > CHAT_ROW_BYTES) throw chatStorageIssue()
}
internal fun chatStorageIssue() = ApiError(413, "这条记录超过本机单行存储的安全容量（1 MiB）；请分段保存，应用没有截短你的输入。")
