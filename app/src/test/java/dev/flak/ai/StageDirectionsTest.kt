package dev.flak.ai

import dev.flak.ai.domain.character.StageDirections
import org.junit.Assert.assertEquals
import org.junit.Test

/** The user, 2026-12-03: no *actions* in asterisks in a character's messenger reply, only her spoken words. */
class StageDirectionsTest {
    @Test fun actionsInAsterisksGoAndSpokenWordsStay() {
        assertEquals("ну ти й нахаба)\nне відпускай", StageDirections.strip("*штовхає тебе в плече* ну ти й нахаба)\n*відсуваюсь* не відпускай"))
        assertEquals("так **дуже** хочу", StageDirections.strip("так **дуже** хочу"))
        assertEquals("2*3 = 6", StageDirections.strip("2*3 = 6"))
        assertEquals("привіт", StageDirections.strip("привіт"))
        // PSY-01 (audit 9.5.0): italics are a stress or a title, never an action to cut; a negation is never cut.
        assertEquals("Я не прийду сьогодні, зрозумів?", StageDirections.strip("Я *не* прийду сьогодні, зрозумів?"))
        assertEquals("Ти мій, ясно?", StageDirections.strip("Ти *мій*, ясно?"))
        assertEquals("дивилась Один вдома і ржала", StageDirections.strip("дивилась *Один вдома* і ржала"))
        assertEquals("I did not say that", StageDirections.strip("I did *not* say that"))
        assertEquals("Ти мій, ясно?", StageDirections.strip("*Ти мій*, ясно?"))
        assertEquals("Ну привіт", StageDirections.strip("*підходить ближче* Ну привіт"))
        assertEquals("б*я, це ж п*здець", StageDirections.strip("б*я, це ж п*здець"))
        assertEquals("Ти ж знаєш, що я не хочу\nТільки не заставляй", StageDirections.strip("(видихаючи, ще тремтячи) Ти ж знаєш, що я не хочу\n(обережно облизуючи) Тільки не заставляй"))
        assertEquals("Ти моя радість", StageDirections.strip("(притискаюсь до тебе) Ти моя радість"))
        assertEquals("(якщо чесно) мені подобається", StageDirections.strip("(якщо чесно) мені подобається"))
        assertEquals("(Чесно кажучи, я сумувала) але все ок", StageDirections.strip("(Чесно кажучи, я сумувала) але все ок"))
        assertEquals("(Nothing new) ok", StageDirections.strip("(Nothing new) ok"))
        assertEquals("(huge day) wow", StageDirections.strip("(huge day) wow"))
        assertEquals("okay", StageDirections.strip("(sighing softly) okay"))
        val codeWithParens = "fun foo(x: Int) {\n    bar(x)\n}"
        assertEquals(codeWithParens, StageDirections.strip(codeWithParens))
        // Standalone parenthetical stage directions & script-play dashes (10.0.0-beta.10 screenshots)
        assertEquals(
            "Отак краще.\n\nПравила прості: руки тримаєш при собі.\n\nІ не поспішай.",
            StageDirections.strip(
                "(Підходжу, дивлюсь на тебе згори вниз, не поспішаю)\n\n" +
                    "— Отак краще.\n\n" +
                    "(Кладу долоні тобі на груди, повільно веду вниз по животу, потім сідаю поруч, але не впритул — так, щоб ти відчував, що близько, і що я ще не даю)\n\n" +
                    "— Правила прості: руки тримаєш при собі.\n\n" +
                    "(нахиляюсь до вуха)\n\n" +
                    "— І не поспішай."
            ),
        )
        assertEquals("Ти живий там?", StageDirections.strip("(Віддихавшись, повертаю голову до тебе)\n\nТи живий там?"))
        assertEquals("Все ковтає він.", StageDirections.strip("(Спершу просто дивлюсь на нього, потім мимоволі фиркаю)\n\n— Все ковтає він."))
        assertEquals(
            "",
            StageDirections.strip("(Дивлюсь на тебе зблизька й цілую — не поспішаючи, довго, щоб ти відчув, що я не біжу)\n\n(Відриваюсь, дихаю)"),
        )
        // Emotional first-person parentheticals stay intact (10.0.0)
        assertEquals("(хвилююся за тебе)", StageDirections.strip("(хвилююся за тебе)"))
        assertEquals("(сподіваюся, ти в порядку) напиши", StageDirections.strip("(сподіваюся, ти в порядку) напиши"))
    }
}
