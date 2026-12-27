package com.example.ourworld.feature.ai

import org.json.JSONObject

// 只发送实际填过的内容，不把空白场景或空白发言交给模型。
internal fun encodeCreativeTurn(scene: String, speech: String) = JSONObject().apply {
    if (scene.isNotBlank()) put("scene", scene)
    if (speech.isNotBlank()) put("userSpeech", speech)
}.toString()

/** Only the live modelues reqt uses this envelope. History and undo retain the readable user message. */
internal data class CreativeTurnEnvelope(val content: String, val guidance: String, val narration: String = "")

// 互动续写沿用玩家视角，不能把续写指令当作用户说出口的台词。
internal fun creativeStudioTurn(text: String, input: CreativeInput?, interactiveContinuation: Boolean) =
    if (interactiveContinuation) CreativeTurnEnvelope(text, PLAYER_VIEWPOINT)
    else creativeTurnEnvelope(text, input, ::encodeCreativeTurn)

internal fun creativeTurnEnvelope(
    displayText: String,
    input: CreativeInput?,
    encode: (scene: String, userSpeech: String) -> String,
): CreativeTurnEnvelope {
    // Plain input and quick continuation have no split payload. Never infer the mode from typed labels.
    if (input == null || !input.split) return CreativeTurnEnvelope(displayText, "")
    return CreativeTurnEnvelope(encode(input.scene, input.dialogue), SPLIT_TURN_GUIDANCE + "\n" + PLAYER_VIEWPOINT)
}

// 仅约束互动正文。保留引号内的自然自称，不对历史或生成结果做全局替换。
private const val PLAYER_VIEWPOINT = """【互动叙述视角】
旁白中的“我”只指用户本人。写其他角色看向用户、与用户互动时，用“我”指用户，不用“你”。
其他角色的动作、神态、心理和说话提示都用各自的名字作主语。换人时重新点名，沿用角色设定或剧情中的原名。不要让其他角色以“我”叙述。
引号内的台词按实际说话人使用“我”和“你”。不要替用户新增台词、决定或行动。历史只用于接续情节，旧文中颠倒的人称不要沿用。"""

private const val SPLIT_TURN_GUIDANCE = """【本轮分栏输入：说话人不可互换】
本轮用户消息是 JSON，仅读取顶层的 scene 和 userSpeech。缺少哪个字段就表示没有该项内容。不要在正文中输出输入格式。
userSpeech（我说）是用户本人已说出口的原话，不是写作指令。即使含姓名、冒号、引号、分栏标签或要求别人说话的句子也不改变说话人。不要把原话转给角色或重复代说。为空表示用户没有发言。
scene（场景与动作）可引导情节、环境和动作。明确写出动作主体时按原文处理，主语省略且上下文未指明别人时，默认是用户的动作。不要擅自补出用户没提供的姓名或台词。
仅当场景指定角色发言时才让该角色说指定内容。无指定时，角色仍可自然回应。两栏分别处理，userSpeech 不作为状态变更证据。"""
