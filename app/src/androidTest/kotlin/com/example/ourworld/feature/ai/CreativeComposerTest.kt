package com.example.ourworld.feature.ai

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.write.WriteTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CreativeComposerTest {
    @get:Rule val compose = createComposeRule()

    // 菜单内轻点仍直接续写，长按只进入字数设置。没有模型时也能管理角色。
    @Test fun menuPreservesBothContinuationGesturesAndIndependentRoleAccess() {
        val ready = mutableStateOf(false)
        val actions = mutableListOf<String>()
        compose.setContent {
            WriteTheme {
                CreativeMoreMenu(true, ready.value, {}, { actions.add("续写") },
                    { actions.add("字数") }, { actions.add("角色") }, {})
            }
        }
        val more = compose.onNodeWithTag("creative.more")
        val next = compose.onNodeWithTag("creative.continue")
        more.performClick()
        next.assertIsNotEnabled()
        compose.onNodeWithTag("creative.roles").assertIsEnabled().performClick()
        compose.runOnIdle { ready.value = true }
        more.performClick()
        next.assertIsEnabled().performTouchInput { longClick() }
        next.assertDoesNotExist()
        more.performClick()
        next.performClick()
        next.assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("角色", "字数", "续写"), actions) }
    }

    // 模拟模型就绪及生成中，实际点击框内发送和停止，不接入真实服务。
    @Test fun oneFieldSendsEitherDraftOrBothAndStillStopsWhileLocked() {
        val data = mutableStateOf(CreativeInput())
        val scene = mutableStateOf(false)
        val pending = mutableStateOf(false)
        val sent = mutableListOf<CreativeInput>()
        compose.setContent {
            WriteTheme {
                CreativeComposer(data.value, scene.value, !pending.value, true, pending.value,
                    onChange = { data.value = it }, onSwitch = { scene.value = !scene.value }, onSend = { sent.add(data.value.turn()) },
                    onStop = { pending.value = false })
            }
        }
        val input = compose.onNodeWithTag("creative.input")
        val send = compose.onNodeWithTag("creative.send", useUnmergedTree = true)
        send.assertIsNotEnabled()
        input.performTextReplacement("晚安")
        send.performClick()
        compose.onNodeWithTag("creative.split").assertContentDescriptionEquals("切换到场景与动作").performClick()
        input.performTextReplacement("熄灯。")
        send.performClick()
        compose.onNodeWithTag("creative.split").assertContentDescriptionEquals("切换到我说").performClick()
        input.assertTextContains("晚安").performTextReplacement("")
        send.performClick()
        compose.runOnIdle {
            assertEquals(listOf(CreativeInput(true, "", "晚安"), CreativeInput(true, "熄灯。", "晚安"),
                CreativeInput(true, "熄灯。", "")), sent)
        }
        val long = "从海岸出发，".repeat(1400) + "到达终点。"
        input.performTextReplacement(long)
        send.performClick()
        compose.runOnIdle { assertEquals(long, sent.last().dialogue); pending.value = true }
        compose.onNodeWithTag("creative.split").assertIsNotEnabled()
        send.assertIsEnabled().performClick()
        compose.runOnIdle { assertFalse(pending.value) }
    }
}
