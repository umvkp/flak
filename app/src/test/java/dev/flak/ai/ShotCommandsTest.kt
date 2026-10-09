package dev.flak.ai

import dev.flak.ai.domain.visual.ShotCommands
import dev.flak.ai.domain.visual.ShotRelation
import org.junit.Assert.*
import org.junit.Test

/** The user's words about the previous character photo fix how the new frame relates to it. */
class ShotCommandsTest {
    @Test fun repeatingTheShotKeepsEverything() {
        listOf("зроби так само", "Юля, зроби так само", "повтори", "повтори ще раз", "таке саме фото", "сделай так же", "the same shot again", "do it again", "repeat the photo")
            .forEach { assertEquals(it, ShotRelation.SAME_SHOT, ShotCommands.relation(it)) }
    }

    @Test fun keepingThePoseAloneRepeatsItAndWithAChangeEditsThePhoto() {
        listOf("повтори позу", "та сама поза", "залиш позу", "keep the pose", "same pose").forEach {
            assertEquals(it, ShotRelation.SAME_SHOT, ShotCommands.relation(it))
        }
        listOf("залиш позу, зміни одяг", "залиш позу, але в червоній сукні", "повтори позу, але без окулярів", "keep the pose but change the dress", "так само, але в білій футболці")
            .forEach { assertEquals(it, ShotRelation.EDIT, ShotCommands.relation(it)) }
    }

    @Test fun anotherAngleChangesOnlyTheViewpoint() {
        listOf("інший ракурс", "з іншого боку", "під іншим кутом", "another angle", "from behind", "з іншого ракурсу, будь ласка")
            .forEach { assertEquals(it, ShotRelation.ANOTHER_ANGLE, ShotCommands.relation(it)) }
    }

    @Test fun ordinaryWordsAreNotCommands() {
        listOf("Привіт", "зроби фото в бікіні на пляжі", "покажи себе", "як справи").forEach { assertNull(it, ShotCommands.relation(it)) }
        // «так само» in a remark is not a command about the photo.
        assertFalse(ShotCommands.commands("ти так само гарна, як учора"))
        assertTrue(ShotCommands.commands("зроби так само"))
        assertTrue(ShotCommands.commands("повтори позу"))
    }
}
