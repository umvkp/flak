package dev.flak.ai

import dev.flak.ai.domain.visual.RuntimeClaimGuard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RuntimeClaimGuardTest {
    @Test fun existingPhotoDiscussionIsNotAnOperation() {
        listOf("Це ж фото raw", "Це фото виглядає як RAW", "Тут немає ретуші", "Це оброблене фото", "Можна змінити світло пізніше").forEach {
            assertTrue(it, RuntimeClaimGuard.candidates(it).isEmpty())
            assertTrue(RuntimeClaimGuard.unsupportedSpans(it, JSONObject().put("unsupported_runtime_claim", true)).isEmpty())
        }
    }

    /**
     * Undressing is no photo: «знімаю» and «скидаю» are also taking clothes off. «знім…»/«сним…» counted as a photo word and
     * «скидаю» as sending, so «Я знімаю футболку і скидаю джинси» in a scene bought a paid truth check that could put «Цю дію
     * з фото не підтверджено.» in the character's line (Character System audit, 4.2.0-rc.6).
     */
    @Test fun undressingInASceneIsNoPhotoClaim() {
        listOf(
            "Я знімаю футболку і повільно скидаю джинси, дивлячись на тебе.",
            "Я скидаю з себе халат і підходжу ближче.",
            "Снимаю платье и бросаю его на пол.",
            "Я кинула сукню на стілець і лягла поруч.",
        ).forEach { assertTrue(it, RuntimeClaimGuard.candidates(it, "Роздягайся").isEmpty()) }
        // A photo named as a noun is still one.
        assertFalse(RuntimeClaimGuard.candidates("Я скинула тобі знімок, глянь.").isEmpty())
        assertFalse(RuntimeClaimGuard.candidates("Я надіслала, лови 😘", "скинь фото").isEmpty())
        // RTE-11 (audit 9.5.0): the same claim without «я» — a verb starting the sentence, or after «щойно».
        listOf("Надіслала, лови 😘", "Скинула тобі фото, дивись 😘", "Щойно відправила фотку", "Sent you a photo 😘").forEach {
            assertFalse(it, RuntimeClaimGuard.candidates(it, "скинь фото").isEmpty())
        }
        assertTrue("an ordinary line is no claim", RuntimeClaimGuard.candidates("Скинула вагу за літо, уявляєш", "як ти?").isEmpty())
    }

    @Test fun onlyUnsupportedCompletedActionClauseIsCorrected() {
        val claim = "Я щойно відредагувала це фото."
        val prose = "Світло тут природне. $claim Теплі тони добре пасують кадру."
        val decision = JSONObject().put("unsupported_spans", JSONArray().put(JSONObject().put("text", claim).put("rule", "unsupported completed action")))
        val corrected = RuntimeClaimGuard.suppress(prose, RuntimeClaimGuard.unsupportedSpans(prose, decision))
        assertFalse(corrected.contains(claim))
        assertTrue(corrected.contains("Світло тут природне"))
        assertTrue(corrected.contains("Теплі тони добре пасують"))
    }

    @Test fun verifierFailureKeepsOrdinaryReply() {
        val prose = "Це фото виглядає як RAW: м’яке світло й природна текстура."
        assertEquals(prose, RuntimeClaimGuard.suppress(prose, RuntimeClaimGuard.unsupportedSpans(prose, null)))
    }

    /** CHR-12: a cut claim leaves no stranded marks (Pixel 10, 2026-10-19: «не дійшло. .», «щось — .», «грудей... .»). */
    @Test fun aCutLeavesNoStrandedPunctuation() {
        assertEquals("Слухай, не дійшло. Так шо не вигадую тобі нічого",
            RuntimeClaimGuard.suppress("Слухай, не дійшло. Фото вже в тебе. Так шо не вигадую тобі нічого", listOf("Фото вже в тебе."), ""))
        assertEquals("Це не ти щось не так зробив, і не зі мною щось.",
            RuntimeClaimGuard.suppress("Це не ти щось не так зробив, і не зі мною щось — я надсилаю тобі фото.", listOf("я надсилаю тобі фото"), ""))
        assertEquals("під душем, обличчям до тебе, камера від грудей... Скажи ще раз",
            RuntimeClaimGuard.suppress("під душем, обличчям до тебе, камера від грудей... Лови фото. Скажи ще раз", listOf("Лови фото"), ""))
        assertEquals("her own «...» and «Що?» stay", "Ну... Що?", RuntimeClaimGuard.tidyCut("Ну... Що?"))
    }

    @Test fun sharedPhotoNounsMatchAcrossGuardAndDecisionPolicy() {
        listOf("фоточку", "картинку", "світлину", "знімок").forEach { noun ->
            assertTrue("policy namesPhoto($noun)", dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy.namesPhoto("Лови $noun"))
            assertFalse("guard candidates($noun)", RuntimeClaimGuard.candidates("Я скинула тобі $noun").isEmpty())
        }
    }
}
