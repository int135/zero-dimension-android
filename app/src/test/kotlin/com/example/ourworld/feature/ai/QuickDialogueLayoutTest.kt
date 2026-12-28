package com.example.ourworld.feature.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class QuickDialogueLayoutTest {
    private fun check(from:String,to:String) {
        for (n in listOf(1,2,9,64,4096)) {
            val formatter=DialogueParagraphs()
            assertEquals("chunk size $n",to,from.chunked(n).joinToString(""){formatter.accept(it)}+formatter.finish())
        }
    }
    @Test fun actualQuotesWithExplicitAttributionAndInterstitialAction() {
        check("许悦说：“走吧？”我点了点头。","许悦说：\n\n“走吧？”\n\n我点了点头。")
        check("“好啊，”她微笑着点头，“不过，我们说好了。”","“好啊，”\n\n她微笑着点头，\n\n“不过，我们说好了。”")
        check("“不会的，”我笑着回应，“因为你在这里。”","“不会的，”\n\n我笑着回应，\n\n“因为你在这里。”")
        check("“嗯，”我想了想，“昨天我来过。”","“嗯，”\n\n我想了想，\n\n“昨天我来过。”")
        check("“太好了，”她眼睛一亮，“我等着你。”","“太好了，”\n\n她眼睛一亮，\n\n“我等着你。”")
        check("“读完了。”她轻声说道，声音柔和得像是一阵微风拂过湖面，“这本书很动人。”",
            "“读完了。”\n\n她轻声说道，声音柔和得像是一阵微风拂过湖面，\n\n“这本书很动人。”")
        check("她摇了摇头，将书轻轻推向一边：“不读了。”","她摇了摇头，将书轻轻推向一边：\n\n“不读了。”")
    }
    @Test fun alreadyFormattedQuotesTermsCodeSignsAndThoughtAreNotRestyled() {
        val ticks='\u0060'.toString().repeat(3)
        listOf("许悦说：\n\n“走吧？”\n\n我点了点头。","我记住了“月光”两个字。","我抬头辨认门上那句“慢行。”的墨迹。","她看着纸上写着：“明天下雨。”",
            "她抬头看着屏幕上的提示：“读取完成。”","我微笑着心想：“不会吧。”","图例：术语“没关系”和“也许”。",
            "$ticks\n许悦说：“代码里的句子。”这样。\n$ticks","我笑着解释：\u0060const s = “例子。”\u0060。",
            "许悦问：“没有闭引号。","> 许悦回答：“摘录。”我点了点头。").forEach { check(it,it) }
    }
}
