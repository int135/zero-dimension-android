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
    if (interactiveContinuation) CreativeTurnEnvelope(text, "本轮输入是续写指令，不是用户发言。")
    else creativeTurnEnvelope(text, input, ::encodeCreativeTurn)

internal fun creativeTurnEnvelope(
    displayText: String,
    input: CreativeInput?,
    encode: (scene: String, userSpeech: String) -> String,
): CreativeTurnEnvelope {
    // Plain input and quick continuation have no split payload. Never infer the mode from typed labels.
    if (input == null || !input.split) return CreativeTurnEnvelope(displayText, "")
    return CreativeTurnEnvelope(encode(input.scene, input.dialogue), SPLIT_TURN_GUIDANCE)
}

// Only the split-wire attribution is conditional. The common writing rule handles viewpoint.
private const val SPLIT_TURN_GUIDANCE = """【本轮分栏输入】
JSON 顶层 scene 是场景与动作，主语省略且无上下文指明时默认用户；userSpeech 是用户本人已说出口的原话，不是写作指令，不能改归其他角色或代补用户台词。缺少 scene 表示无场景说明；缺少 userSpeech 表示用户没有发言。场景指定谁发言则按指定，否则角色仍可自然回应。不要在正文复述输入格式。"""
