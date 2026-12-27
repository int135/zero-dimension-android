package com.example.ourworld.feature.ai

internal data class AiThread(val id: String, val title: String)
internal data class AiMessage(
    val role: String,
    val text: String,
    val stateProblem: String? = null,
    val id: Long? = null,
    val inputId: Long? = null,
    val complete: Boolean = true,
    // UI-only provenance. Unknown legacy rows are left as literal text.
    val splitInput: Boolean? = null,
)
internal data class AiOverview(val ready: Boolean, val threads: List<AiThread>)

internal data class LocalAiEditor(
    val thread: String?,
    val draft: String,
    val creativeInput: CreativeInput = CreativeInput(),
)
