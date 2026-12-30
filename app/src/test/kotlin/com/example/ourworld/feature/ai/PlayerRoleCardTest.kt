package com.example.ourworld.feature.ai

import org.junit.Assert.*
import org.junit.Test

class PlayerRoleCardTest {
    @Test fun nameIsAnOptionalBackwardCompatibleField() {
        val old = PlayerRoleCard.decode("""{"identity":"学生","personality":"平静","background":"新来","relationships":"同学","customPrompt":"自然"}""")
        assertEquals("", old.name)
        assertEquals("学生", old.identity)
        assertEquals("自然", old.customPrompt)
        val named = old.copy(name = "小林")
        assertEquals(named, PlayerRoleCard.decode(named.encode()))
        assertTrue(named.promptSections().data.contains("姓名：\n小林"))
        assertFalse(named.promptSections().rules.contains("小林"))
        assertEquals("", PlayerRoleCard().encode())
        assertTrue(PlayerRoleCard.decode("").isEmpty)
        assertFalse(PlayerRoleCard(name = "小林").isEmpty)
    }

    @Test fun unnamedPlayerStillSendsNameRuleWithoutInventingCardData() {
        val empty = PlayerRoleCard()
        assertEquals(PLAYER_NAME_RULE, empty.prompt())
        assertEquals(PLAYER_NAME_RULE, empty.promptSections().rules)
        assertEquals("", empty.promptSections().data)
        assertEquals("正文规则\n\n" + PLAYER_NAME_RULE, "正文规则".withPlayerRole(empty))
    }

    @Test fun nonEmptyCardStillKeepsPlayerOutOfCandidateRoles() {
        val card = PlayerRoleCard(name = "小林")
        assertTrue(card.validated().prompt().contains("玩家不属于候选发言角色。"))
        assertTrue(card.prompt().contains(PLAYER_NAME_RULE))
        assertTrue(card.prompt().contains("姓名：\n小林"))
    }
}
