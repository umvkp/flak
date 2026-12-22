package dev.flak.ai

import dev.flak.ai.domain.visual.ShotCommands
import dev.flak.ai.domain.visual.ShotRelation
import org.junit.Assert.*
import org.junit.Test

/** The user's words about the previous character photo fix how the new frame relates to it. */
class ShotCommandsTest {
    @Test fun repeatingTheShotKeepsEverything() {
        listOf("зроби так само", "Character 2, зроби так само", "повтори", "повтори ще раз", "таке саме фото", "сделай так же", "the same shot again", "do it again", "repeat the photo")
            .forEach { assertEquals(it, ShotRelation.SAME_SHOT, ShotCommands.relation(it)) }
    }

    @Test fun keepingThePoseAloneRepeatsItAndWithAChangeEditsThePhoto() {
        listOf("повтори позу", "та сама поза", "залиш позу", "keep the pose", "same pose").forEach {
            assertEquals(it, ShotRelation.SAME_SHOT, ShotCommands.relation(it))
        }
        listOf("залиш позу, зміни одяг", "залиш позу, але в червоній сукні", "повтори позу, але без окулярів", "keep the pose but change the dress", "так само, але в білій футболці")
            .forEach { assertEquals(it, ShotRelation.EDIT, ShotCommands.relation(it)) }
    }

    @Test fun pureCameraRequestsPreserveTheMomentWithoutBlockingExplicitChanges() {
        listOf("Покажи з іншого боку", "з іншого ракурсу, будь ласка", "під іншим кутом", "another angle",
            "show me from the other side", "с другого ракурса").forEach {
            org.junit.Assert.assertTrue(it, ShotCommands.angleOnly(it))
        }
        listOf("інший ракурс і посміхнись", "покажи з іншого боку в синій сорочці", "another angle but at night",
            "ти сидиш з іншого боку", "поміняй позу", "не змінюй ракурс").forEach {
            org.junit.Assert.assertFalse(it, ShotCommands.angleOnly(it))
        }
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
        // RTE-04 (audit 9.5.0): a remark, a question or a negation right after her photo is no command.
        listOf("З іншого боку, я розумію чому ти втомилась", "Чому знову та сама поза?", "Не треба та сама поза", "Мені так само подобаються твої фото",
            "Повтори що ти сказала", "Давай так само ввечері поговоримо", "He came up from behind and scared me").forEach { assertFalse(it, ShotCommands.commands(it)) }
        listOf("Зроби з іншого ракурсу", "інший ракурс", "залиш позу, зміни одяг на червону сукню", "не змінюй позу", "Повтори зйомку").forEach { assertTrue(it, ShotCommands.commands(it)) }
    }

    @Test fun anAttachedPhotoToRecreateIsRoutedAsANewCharacterPhoto() {
        val ctx = dev.flak.ai.domain.visual.RouterContext(type = dev.flak.ai.data.ConversationType.CHARACTER, characterName = "Character 2",
            hasActiveImage = true, lastTurnWasImage = true, activeImageIsCharacter = true, attachedImages = 1)
        listOf("Character 2, зроби як на цьому фото", "повтори з Галею", "зроби так само, як тут").forEach {
            assertEquals(it, dev.flak.ai.domain.visual.ImageIntent.CHARACTER_PHOTO, dev.flak.ai.domain.visual.MultimodalIntentRouter.route(it, ctx).intent)
        }
        // An edit verb aimed at the attached photo still edits it.
        assertTrue(dev.flak.ai.domain.visual.MultimodalIntentRouter.route("зміни на цьому фото фон", ctx).intent.name.contains("EDIT"))
    }

    @Test fun keepingThePoseOfAnAttachedPhotoTakesOnlyItsPoseAndFraming() {
        listOf("повтори позу", "та сама поза, що тут", "тільки позу").forEach {
            assertEquals(it, listOf(dev.flak.ai.domain.visual.ReferenceRole.POSE, dev.flak.ai.domain.visual.ReferenceRole.FRAMING), dev.flak.ai.domain.visual.ReferenceModes.of(it, true))
        }
    }
}
