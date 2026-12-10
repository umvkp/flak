package dev.flak.ai

import dev.flak.ai.data.ConversationType
import dev.flak.ai.domain.visual.*
import org.junit.Assert.*
import org.junit.Test

/** Natural-language matrix for the multimodal router (context-dependent routing). */
class VisualRouterTest {
    private val main = RouterContext(ConversationType.MAIN)
    private val mainAfterImage = RouterContext(ConversationType.MAIN, hasActiveImage = true, lastTurnWasImage = true, visualTopic = true)
    private val mainVisualTalk = RouterContext(ConversationType.MAIN, visualTopic = true)
    private val character = RouterContext(ConversationType.CHARACTER, characterName = "Оксана")
    private val characterAfterPhoto = RouterContext(ConversationType.CHARACTER, characterName = "Оксана", hasActiveImage = true, lastTurnWasImage = true, activeImageIsCharacter = true)

    private fun intent(text: String, ctx: RouterContext) = MultimodalIntentRouter.route(text, ctx).intent

    private fun direct(text: String, ctx: RouterContext) = MultimodalIntentRouter.route(text, ctx).direct

    @Test
    fun explicitRequestsGenerateWithoutAnyMode() {
        listOf("намалюй кота астронавта", "створи мені логотип", "згенеруй фото заходу сонця над морем", "зроби картинку з драконом", "зроби ілюстрацію до казки", "зроби аватар у стилі аніме", "draw a cat astronaut").forEach {
            assertEquals(it, ImageIntent.GENERATE_IMAGE, intent(it, main))
            assertTrue(it, direct(it, main))
        }
        assertEquals(ImageIntent.GENERATE_IMAGE, intent("покажи як виглядатиме", mainVisualTalk))
    }

    @Test
    fun questionsAboutImagesStayText() {
        listOf("Розкажи, як зробити логотип", "що таке селфі?", "Як зробити гарне фото на телефон?", "How to draw a cat?", "поясни, що таке RAW фото").forEach {
            assertEquals(it, ImageIntent.TEXT_RESPONSE, intent(it, main))
        }
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("що таке селфі?", character))
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("скинеш селфі?", character))
        assertTrue(MultimodalIntentRouter.asksWhetherToShareImage("скинеш селфі?"))
        assertFalse(MultimodalIntentRouter.asksWhetherToShareImage("скинь селфі"))
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("покажи як це працює", character))
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("привіт, як справи?", characterAfterPhoto))
    }

    @Test
    fun shortCommandAfterVisualDiscussionGenerates() {
        assertEquals(ImageIntent.GENERATE_IMAGE, intent("зроби", mainVisualTalk))
        assertTrue(direct("зроби його", mainVisualTalk))
        assertTrue(direct("Зроби", mainAfterImage))
        // ROUTE-22: the latest reply offered the picture, the user's lines named none.
        assertTrue(direct("Зроби", RouterContext(ConversationType.MAIN, latestReplyOffersPicture = true)))
        // Without a visual topic "зроби" alone is not an image request.
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("зроби", main))
    }

    /**
     * ROUTE-22: a picture the latest reply offers is read from its last sentences, never from a word earlier in it. The engine
     * half (the model's words make no visual talk) is `VisualEngineTest#aModelsWordIsNoVisualTalkForABareDoIt`.
     */
    @Test
    fun aBareDoItAnswersWhatTheLatestReplyOffered() {
        listOf(
            "Ось концепція логотипу для кав'ярні: тепла коричнева гама, чашка в колі.\n\nМожу згенерувати зображення цього логотипу.",
            "Ось план постера. Хочете, я намалюю ескіз?",
            "Here is the layout. Shall I draw it?",
            "Опис готовий. Якщо хочете, зроблю ілюстрацію до нього.",
        ).forEach { assertTrue(it, MultimodalIntentRouter.offersPicture(it)) }
        listOf(
            // «картина» as «the overall picture», and an offer of more text.
            "Це дає загальну картину загроз.\n\nПерелік індикаторів нижче.\n\nМожу зробити детальний розбір кожного пункту.",
            "Можу намалювати схему потом.\n\nА поки що ось повний розбір першого кроку.\n\nДалі буде другий крок, третій і четвертий.\n\nЯкщо треба, скажіть.",
            "Скриншот показує помилку в конфігурації. Можу пояснити, як її виправити.",
            "",
        ).forEach { assertFalse(it, MultimodalIntentRouter.offersPicture(it)) }
    }

    @Test
    fun typedSceneUpdatesCompleteOnlyAPendingCharacterPhotoAction() {
        val pending = character.copy(pendingCharacterPhoto = true)
        listOf("Та роби з балкону кажу", "З кухні", "Зробити фото з балкону").forEach {
            assertEquals(it, ImageIntent.CHARACTER_PHOTO, intent(it, pending))
            assertTrue(it, direct(it, pending))
        }
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("З кухні", character))
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("поясни, як це працює", pending))
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("Забудь про фото", pending))
        listOf("з кухні", "з балкону", "тепер з балкону", "ще одне з кухні").forEach {
            assertEquals(it, ImageIntent.CHARACTER_PHOTO, intent(it, characterAfterPhoto))
        }
        assertEquals(ImageIntent.GENERATE_IMAGE, intent("тепер з балкону", mainAfterImage))
        assertTrue(ImageReferentResolver.isFreshDescription("Зробити фото з балкону"))
        assertTrue(ImageReferentResolver.isFreshDescription("фото з кухні"))
        assertFalse(ImageReferentResolver.isFreshDescription("те фото з кухні"))
    }

    @Test
    fun existingImageLookupDoesNotGenerateOrReplaceAnEditAction() {
        assertEquals(ImageIntent.IMAGE_LOOKUP, intent("покажи фото 2", mainAfterImage))
        assertEquals(ImageIntent.IMAGE_LOOKUP, intent("покажи те фото з кухні", characterAfterPhoto))
        assertFalse(direct("покажи фото 2", mainAfterImage))
        assertEquals(ImageIntent.EDIT_IMAGE, intent("візьми фото 2 як базу й зміни фон", mainAfterImage))
        assertEquals(ImageIntent.GENERATE_IMAGE, intent("зроби фото з кухні", mainAfterImage))
    }

    @Test
    fun imageCancellationNeedsItsOwnActiveOrPendingContext() {
        val pending = character.copy(pendingCharacterPhoto = true)
        listOf("Забудь про фото", "Не треба фото", "скасуй", "передумав").forEach {
            assertEquals(it, ImageIntent.TEXT_RESPONSE, intent(it, pending))
            assertTrue(it, MultimodalIntentRouter.cancelsImageAction(it, hasPendingAction = true))
        }
        assertFalse(MultimodalIntentRouter.cancelsImageAction("передумав"))
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("передумав", character))
        assertFalse(MultimodalIntentRouter.cancelsImageAction("скасуй поїздку", hasPendingAction = true))
        assertFalse(MultimodalIntentRouter.cancelsImageAction("Зроби нову версію цього знімка без віньєтки"))
    }

    @Test
    fun followUpsContinueOrEditTheCurrentImage() {
        listOf("ще одне", "ще", "з іншого ракурсу", "таке саме", "тепер ввечері").forEach { assertEquals(it, ImageIntent.CONTINUE_IMAGE, intent(it, mainAfterImage)) }
        listOf("зроби фон трохи світлішим, більше нічого не змінюй", "прибери це", "залиш все, тільки вечір", "зроби його квадратним", "а тепер без тексту").forEach { assertEquals(it, ImageIntent.EDIT_IMAGE, intent(it, mainAfterImage)) }
        // No image in this chat: nothing to continue (no cross-chat inheritance).
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("ще одне", main))
        assertEquals(ImageIntent.EDIT_IMAGE, intent("поверни попередній варіант", mainAfterImage))
        assertEquals(ImageIntent.GENERATE_IMAGE, intent("зроби фото з котом", mainAfterImage))
    }

    /**
     * ROUTE-21 (the user, 2026-10-30: «просив модель продовжити код і написав ще і модель почала фото робити»): in the main
     * chat an image delivered earlier is no reason to read «ще» or «давай» after a code answer as that image's next frame.
     * A continuation cue continues the image only while it is the latest reply, or when the words name a picture.
     */
    @Test
    fun aContinuationAfterACodeAnswerIsNoImageThoughTheChatHasOne() {
        val imageEarlier = RouterContext(ConversationType.MAIN, hasActiveImage = true, lastTurnWasImage = false)
        listOf("ще", "Ще", "ще продовж", "давай ще", "давай", "зроби так само для іншої функції").forEach {
            assertFalse("«$it» after a code answer is no image", MultimodalIntentRouter.route(it, imageEarlier).direct)
        }
        // The picture named in the words still continues it; the same subject named still points at it.
        assertTrue(MultimodalIntentRouter.route("ще одне фото", imageEarlier).intent.isImage)
        assertTrue(intent("її ж, але на пляжі", imageEarlier).isFollowUp)
        // Right after the image, «ще» is its next frame as before.
        assertEquals(ImageIntent.CONTINUE_IMAGE, intent("ще", mainAfterImage))
    }

    // Device FAIL (dev.10): "згенеруй цю саму дівчину але світле волосся на кухні" made a new person.
    @Test
    fun sameSubjectFollowUpsContinueThePreviousImage() {
        val same = listOf(
            "згенеруй цю саму дівчину але світле волосся на кухні",
            "її ж, але на пляжі",
            "його ж у капелюсі",
            "того самого кота, але вночі",
            "те саме, але взимку",
            "цього ж хлопця в костюмі",
            "same girl but with red hair",
            "залиш її, але в червоній сукні",
        )
        same.forEach {
            assertTrue(it, MultimodalIntentRouter.sameSubject(it))
            assertTrue(it, intent(it, mainAfterImage).isFollowUp)
            assertTrue("direct, not left to the text model: $it", direct(it, mainAfterImage))
            assertFalse("never self-contained: $it", MultimodalIntentRouter.route(it, mainAfterImage).selfContained)
        }
        assertEquals(ImageIntent.EDIT_IMAGE, intent("зміни тільки волосся на світле", mainAfterImage))
        listOf("згенеруй дівчину на кухні", "намалюй кота", "зроби фото моря").forEach { assertFalse(it, MultimodalIntentRouter.sameSubject(it)) }
        // No picture in this chat: nothing to continue.
        assertFalse(intent("згенеруй цю саму дівчину але світле волосся на кухні", main).isFollowUp)
        // In a character chat it stays a photo of the character.
        assertEquals(ImageIntent.CHARACTER_PHOTO, intent("її ж, але на кухні, фото", characterAfterPhoto))
    }

    @Test
    fun characterChatPhotoRequestsAreOfTheCharacter() {
        listOf("покажи фото", "зроби фото", "скинь фото", "селфі", "скинь селфі", "покажи себе", "покажи як ти п'єш каву", "зроби RAW фото", "фото raw дівчина та сама").forEach {
            assertEquals(it, ImageIntent.CHARACTER_PHOTO, intent(it, character))
            assertTrue(it, direct(it, character))
        }
        listOf("ще одне", "ще фото", "з іншого ракурсу").forEach { assertEquals(it, ImageIntent.CHARACTER_PHOTO, intent(it, characterAfterPhoto)) }
        assertEquals(ImageIntent.CHARACTER_IMAGE_EDIT, intent("зміни тільки светр на білий", characterAfterPhoto))
    }

    /**
     * BUG8 (device report): "скинь фото на свій розсуд" (send a photo at your own discretion) often
     * produced no photo at all. It must route unambiguously to a direct character photo, same as
     * "скинь фото" — and a bare, later "на свій розсуд" answering the same photo topic (without
     * repeating "фото") must too. But the same phrase answering an unrelated question must never be
     * hijacked into a photo request.
     */
    @Test
    fun discretionPhrasingIsAnUnambiguousCharacterPhotoRequest() {
        listOf("скинь фото на свій розсуд", "зроби селфі на свій розсуд", "надішли фото, як сама вважаєш за потрібне").forEach {
            assertEquals(it, ImageIntent.CHARACTER_PHOTO, intent(it, character))
            assertTrue(it, direct(it, character))
        }
        // IMG-01/10, user 2026-10-14: the bare permission does not authorize a purchase.
        // Contextual consent is still interpreted, rather than silently dropped.
        val bare = MultimodalIntentRouter.route("на свій розсуд", characterAfterPhoto)
        assertFalse(bare.direct)
        assertTrue(dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy.needsModel(bare, characterAfterPhoto, "на свій розсуд", false, false))
        // The same bare phrase with no visual context at all must not be hijacked into a photo.
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("на свій розсуд", character))
    }

    /**
     * Contract IMG-01. Pixel 10, 2026-10-14, Character 1 («Лише на прохання»): she talked about clearing out his wardrobe, the
     * previous turn was text, and «Зай ррби все на свій розсуд» started Seedream 4.5 (0.95, "leaves … to the character's own
     * discretion"): a photo anywhere in the chat (its visual topic) or any verb made the phrase a photo request. A general
     * permission to act asks for no picture. (Right after a photo the bare phrase stays a photo: BUG8, test above.)
     */
    @Test
    fun aGeneralPermissionToActIsNoPhotoRequest() {
        listOf("Зай ррби все на свій розсуд", "Зай роби все на свій розсуд", "Кароч проїхали. Роби на свій розсуд.",
            "роби як сама вважаєш", "зроби на свій розсуд",
            "Ми в мене вдома, ти прибираєш мою шафу. Зай роби все на свій розсуд.").forEach { text ->
            listOf(character, character.copy(visualTopic = true), characterAfterPhoto).forEach { ctx ->
                val routed = MultimodalIntentRouter.route(text, ctx)
                assertFalse("$text topic=${ctx.visualTopic}: ${routed.reason}", routed.intent.isImage && routed.direct)
            }
        }
    }

    /** Contract IMG-02: what asked for a photo still does, with or without the discretion phrase. */
    @Test
    fun photoRequestsStillStartAPhoto() {
        listOf("зроби селфі", "зроби фото де ти", "зроби себе в червоній сукні", "скинь де ти", "скинь фото на свій розсуд",
            "зроби селфі на свій розсуд", "покажи себе", "Зай, скинь фото").forEach { text ->
            val routed = MultimodalIntentRouter.route(text, character.copy(visualTopic = true))
            assertEquals("$text: ${routed.reason}", ImageIntent.CHARACTER_PHOTO, routed.intent)
            assertTrue("$text: ${routed.reason}", routed.direct)
        }
    }

    @Test
    fun genericImagesInCharacterChatDoNotUseTheCharacter() {
        listOf("створи логотип для мого магазину", "намалюй постер для концерту").forEach { assertEquals(it, ImageIntent.GENERATE_IMAGE, intent(it, character)) }
    }

    @Test
    fun sceneStatementIsNotAPhotoRequest() {
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("тепер ти вже вдома на дивані", characterAfterPhoto))
    }

    /**
     * Device FAIL (dev.14): after a beach character photo, "в купальнику" and "відкритий живіт" fell
     * through to the text model (DeepSeek) instead of continuing the photo, while "Character 2 фото" (which
     * repeats the noun "фото") already worked. These are outfit/appearance fragments with no verb,
     * noun-of-picture, or continuation word of their own — they only make sense as a change to the
     * active photo, so they must route as CHARACTER_IMAGE_EDIT precisely when (and only when) a
     * character photo is actually active; the same fragment in a plain chat stays plain text.
     */
    @Test
    fun outfitFragmentsAfterAnActivePhotoContinueItInsteadOfFallingToText() {
        listOf("в купальнику", "відкритий живіт", "ззаду", "topless", "у бікіні").forEach {
            assertEquals(it, ImageIntent.CHARACTER_IMAGE_EDIT, intent(it, characterAfterPhoto))
            assertTrue(it, direct(it, characterAfterPhoto))
        }
        // No active character photo: the same fragment is just a text reply, never image generation.
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("в купальнику", character))
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("в купальнику", main))
        // Regressions this must not break: ordinary replies and scene statements stay text.
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("привіт, як справи?", characterAfterPhoto))
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("тепер ти вже вдома на дивані", characterAfterPhoto))
        assertEquals(ImageIntent.CHARACTER_PHOTO, intent("Оксана фото", characterAfterPhoto))
    }

    /**
     * DEVICE FAIL (dev.15): "Кохання моє а скинь селфі" → photo generated → "Так кохана це не ти"
     * (rejection) → "Та давай скидай" fell to the text model, which denied having any way to send a
     * photo despite having just generated one. The rejection alone stays text (the character may
     * want to respond first); the short follow-up after it must regenerate; an explicit "перероби"
     * regenerates immediately; and none of this may fire without an active character photo, or for
     * the same ambiguous words in an unrelated conversation.
     */
    @Test
    fun rejectedCharacterPhotoRegeneratesOnTheNextShortFollowUp() {
        // The rejection statement by itself is not a request — the character may reply in text first.
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("Так кохана це не ти", characterAfterPhoto))
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("не схожа зовсім", characterAfterPhoto))
        val pending = characterAfterPhoto.copy(pendingImageCorrection = true)
        listOf("Та давай скидай", "давай", "скидай", "ще раз", "спробуй ще").forEach {
            assertEquals(it, ImageIntent.CHARACTER_PHOTO, intent(it, pending))
            assertTrue(it, direct(it, pending))
        }
        // An explicit ask to redo regenerates immediately, without needing the pending-correction state.
        assertEquals(ImageIntent.CHARACTER_PHOTO, intent("перероби", characterAfterPhoto))
        assertEquals(ImageIntent.CHARACTER_PHOTO, intent("зроби нормально", characterAfterPhoto))
        // No active character photo: the same words are never hijacked.
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("давай", character.copy(pendingImageCorrection = true)))
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("перероби", character))
        // A longer, unrelated sentence starting with "давай" (no pending correction match) stays text.
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("давай підемо в кіно", pending))
    }

    @Test
    fun rawIsAStyleNotASubject() {
        val r = MultimodalIntentRouter.route("зроби RAW фото", character)
        assertEquals("RAW_PHONE", r.style)
        assertEquals(ImageIntent.CHARACTER_PHOTO, r.intent)
        assertEquals("RAW_PHONE", MultimodalIntentRouter.route("звичайне фото з телефону", character).style)
    }

    @Test
    fun countAndSelfContainment() {
        assertEquals(3, MultimodalIntentRouter.route("зроби три варіанти логотипу", main).count)
        assertTrue(MultimodalIntentRouter.selfContained("намалюй кота астронавта на Місяці"))
        assertFalse(MultimodalIntentRouter.selfContained("зроби його"))
        assertFalse(MultimodalIntentRouter.selfContained("зроби логотип"))
    }

    @Test
    fun imageModeForcesAnImageButKeepsTheSubjectRule() {
        val forced = character.copy(forceImage = true)
        assertEquals(ImageIntent.CHARACTER_PHOTO, intent("фото raw дівчина та сама", forced))
        assertEquals(ImageIntent.GENERATE_IMAGE, intent("логотип кав'ярні", forced))
        assertEquals(ImageIntent.CONTINUE_IMAGE, intent("фото raw дівчина та сама", mainAfterImage.copy(forceImage = true)))
    }

    @Test
    fun visualContextMergePreservesUnchangedFields() {
        val cafe = VisualContext(subject = "woman", environment = "cafe by the window", action = "drinking coffee", clothing = "black shirt", lighting = "daylight")
        val next = cafe.merge(VisualContext(action = "looking out of the window"))
        assertEquals("cafe by the window", next.environment)
        assertEquals("black shirt", next.clothing)
        assertEquals("looking out of the window", next.action)
        assertEquals("daylight", next.lighting)
        val prompt = ImagePromptCompiler.compile(next, ImageIntent.CONTINUE_IMAGE, "gaze out of the window")
        assertTrue(prompt.contains("change only: gaze out of the window"))
    }

    @Test
    fun objectEditPlanKeepsOperationAndDestinationWhileChangingTheExactTarget() {
        val keys = VisualContext(objects = "keys, car fob, purple bunny keychain", editTarget = "keys", editOperation = "move", editDestination = "centre")
        val bunny = keys.merge(VisualContext(editTarget = "purple bunny keychain"))
        assertEquals("purple bunny keychain", bunny.editTarget)
        assertEquals("move", bunny.editOperation)
        assertEquals("centre", bunny.editDestination)
        val prompt = ImagePromptCompiler.compile(bunny, ImageIntent.EDIT_IMAGE, "move the keychain the same way")
        assertTrue(prompt.contains("Target object only: purple bunny keychain"))
        assertTrue(prompt.contains("Destination: centre"))
        assertTrue(prompt.contains("Preserve every unrelated object"))
        assertEquals(ImageIntent.EDIT_IMAGE, intent("перемісти ключі на центр", mainAfterImage))
        assertEquals(ImageIntent.EDIT_IMAGE, intent("брелок від ключів так само перемісти", mainAfterImage))
    }

    @Test
    fun referentResolverPicksOrdinalFromLastBatch() {
        val batch = listOf("image/png|/a.png", "image/png|/b.png", "image/png|/c.png")
        assertEquals("image/png|/b.png", ImageReferentResolver.resolve("зроби ще як другий", "image/png|/a.png", batch))
        assertEquals("image/png|/a.png", ImageReferentResolver.resolve("зроби ще", "image/png|/a.png", batch))
    }

    /**
     * DEVICE FAIL (dev.18): "Не роби фото" was routed exactly like "Фото дай" (visualNoun/
     * characterPhotoNoun match "фот" with no notion of negation at all) — a real image
     * GenerationJob/provider call was made, with the photo even coming out semantically shaped by
     * the negation ("stop" hand gesture). Root cause: the router's positive keyword rules have no
     * negation awareness. Fixed with a deterministic negation check ([MultimodalIntentRouter.negatesPhoto])
     * that wins over every positive rule; re-checked again at the actual tool-execution boundary in
     * ChatEngine so a model that ignores the negation still cannot make a real provider call.
     */
    @Test
    fun explicitNegativePhotoInstructionsNeverRouteToImageGeneration() {
        listOf("Не роби фото", "не треба фото", "не генеруй фото", "без фото", "ні, фото не треба", "no photo please", "don't take a photo").forEach {
            assertEquals(it, ImageIntent.TEXT_RESPONSE, intent(it, character))
            assertFalse(it, direct(it, character))
        }
        // Same in a plain (non-character) chat and under forced image mode — the invariant is unconditional.
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("не роби фото", main))
        assertFalse(MultimodalIntentRouter.route("не роби фото", character.copy(forceImage = true)).intent.isImage)
        // An active image / continuation context must not override an explicit negation either.
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("не треба більше фото", characterAfterPhoto))
    }

    /**
     * CANCEL-01 (backup 2026-10-26, main chat 20:18 and 20:22): the user's 4 105-character request to turn
     * an attached photo into a profile photo says «NOT a professional photoshoot» — a kind of photo, not
     * «do not make one». It was read as a cancel and every generate_image call of both turns was refused.
     */
    @Test
    fun aNegatedKindOfPhotoIsNoCancel() {
        val prompt = javaClass.classLoader!!.getResource("fixtures/routing/transform_casual_photo_prompt.txt")!!.readText()
        assertFalse(MultimodalIntentRouter.cancelsImageAction(prompt, hasPendingAction = true))
        assertFalse(MultimodalIntentRouter.cancelsImageAction(prompt))
        listOf(
            "The goal is a photo that looks like a talented friend caught the person on a really good day - NOT a professional photoshoot, and NOT an AI glamour render.",
            "Зроби фото без фотошопу", "Зроби фото, але не селфі", "Скинь фото, тільки не дзеркальне селфі", "not a studio photo, a candid one — make it",
        ).forEach { assertFalse(it, MultimodalIntentRouter.negatesPhoto(it)) }
        // The negated action stays a cancel, also with a reason or a request for words after it.
        listOf("Не роби фото, я за кермом", "Не надсилай мені більше фото", "Не скидай фото зараз, скинеш пізніше", "don't send me any more photos",
            "Не треба фото, просто розкажи").forEach { assertTrue(it, MultimodalIntentRouter.negatesPhoto(it)) }
    }

    /** RTE-06 (audit 9.5.0): «фото» of someone or something else, or for someone else, is no plain command for her photo. */
    @Test
    fun aPhotoOfSomethingElseIsNoPlainCommandForHers() {
        listOf("Покажи фото мамі, їй сподобається", "Роби що хочеш з тими фото", "Make sure you delete those photos", "Скинь фото кота", "Send me a picture of your cat")
            .forEach { assertFalse(it, MultimodalIntentRouter.plainPictureCommand(it, "Оля")) }
        listOf("Скинь фото", "Скинь мені своє фото", "Скинь фото в сукні", "Send me a photo please").forEach { assertTrue(it, MultimodalIntentRouter.plainPictureCommand(it, "Оля")) }
    }

    /** RTE-03 (audit 9.5.0): «Ні,» answers her line; «why not» and «без твого фото» ask or miss — none of them is a cancel. */
    @Test
    fun anAnswerNoBeforeARequestIsNoCancel() {
        listOf("Ні, скинь фото", "Ні, зроби фото на кухні", "Ні, хочу фото", "No, send me a photo", "Why not send me a selfie?", "Сумно без твого фото",
            "Чому б не скинути фото?").forEach {
            assertFalse(it, MultimodalIntentRouter.negatesPhoto(it))
            assertFalse(it, MultimodalIntentRouter.cancelsImageAction(it, hasPendingAction = true))
        }
        listOf("Ні, фото не треба", "ні, не треба фото", "No, don't send a photo", "Ні. Не скидай фото").forEach { assertTrue(it, MultimodalIntentRouter.negatesPhoto(it)) }
    }

    @Test
    fun positivePhotoRequestsStillRouteNormallyAlongsideNegation() {
        // The negation check must not become a blanket ban on the word "фото": genuine positive asks
        // (dev.17/dev.18's own "Фото дай" / "покажи фото" repros) still work exactly as before.
        listOf("зроби фото", "фото дай", "покажи фото").forEach {
            assertEquals(it, ImageIntent.CHARACTER_PHOTO, intent(it, character))
            assertTrue(it, direct(it, character))
        }
    }

    /**
     * "Інший одяг давай" and "таку саму, але…" are the SAME continuation cue as the already-working
     * "інший ракурс" / "така сама" — just a different Ukrainian case ending, not a different meaning.
     * They used to fall through as an unrelated new scene instead of a delta on the current one.
     */
    @Test
    fun contextualDeltaPhrasesWithDifferentCaseEndingsAreRecognizedAsContinuations() {
        listOf("Інший одяг давай", "інше вбрання", "з іншого ракурсу", "таку саму, але усміхнену", "ще одну", "ще").forEach {
            assertTrue("«$it» must be recognized as continuing the active photo, not starting a new one", SceneMode.continues(it, ImageIntent.CHARACTER_PHOTO))
        }
        // An explicit new scene (states its own location) is correctly NOT a continuation cue.
        assertFalse(SceneMode.continues("а тепер на вулиці, у парку", ImageIntent.CHARACTER_PHOTO))
    }

    /**
     * DEVICE-shaped example: "Character 2 sends beach + winter coat; user: 'зніми шубу, жара ж'" must be
     * understood as a delta ON that photo (remove the coat), not a brand-new scene description. Two
     * bugs compounded before this fix: `continues()` had no cue for a clothing-removal imperative,
     * AND `selfContained()` — once the imperative/medium words were stripped — read "шубу жара" as a
     * complete new-picture description on its own, so BOTH the stored scene (beach) and the previous
     * image reference were dropped, producing an unrelated photo instead of the same one, undressed.
     */
    @Test
    fun aClothingModifyImperativeContinuesTheActivePhotoInsteadOfDescribingANewOne() {
        val texts = listOf("Оксана, зніми шубу, жара ж", "перевдягнись у щось інше", "поміняй одяг")
        texts.forEach {
            assertTrue("«$it» must continue the active photo", SceneMode.continues(it, ImageIntent.CHARACTER_PHOTO))
            assertFalse("«$it» must not be read as a self-contained new-picture description", MultimodalIntentRouter.selfContained(it))
        }
    }

    /**
     * dev.23 DEVICE FAIL: "покажи" (show) is a real photo-request verb ("покажи своє фото") but the
     * same verb also appears in purely informational messages that have nothing to do with a
     * picture. The router itself already never routes these DIRECT (no visual noun anywhere), but a
     * model offered the image tool this turn could still independently decide to call it anyway,
     * purely because that one literal word is present — the actual execution-boundary guard
     * (ChatEngine) is what this function backs; verified here directly since it is a pure classifier.
     */
    @Test
    fun showVerbInAnInformationalQuestionIsNeverConfusedWithAPictureRequest() {
        listOf("Покажи, як це працює", "покажи де налаштування", "Покажи приклад", "покажи різницю між ними", "show me how this works", "show me where the settings are").forEach {
            assertFalse("never DIRECT-routed as an image request", direct(it, main))
            assertTrue("«$it» must be recognized as informational despite the show/create verb", MultimodalIntentRouter.looksLikeAnImageCommandButAsksAboutTheTopicInstead(it))
        }
        // Real photo requests using the exact same verb must never be affected.
        listOf("покажи своє фото", "покажи себе", "покажи, як ти виглядаєш", "show me a selfie").forEach {
            assertFalse("«$it» is a real photo request, not informational", MultimodalIntentRouter.looksLikeAnImageCommandButAsksAboutTheTopicInstead(it))
        }
        // Ordinary chat with no show/create verb at all must never trigger this guard (Character
        // autonomous/NATURAL photo offers do not depend on any such verb being present).
        listOf("як твої справи сьогодні?", "де ти зараз живеш?", "").forEach {
            assertFalse(MultimodalIntentRouter.looksLikeAnImageCommandButAsksAboutTheTopicInstead(it))
        }
    }

    @Test
    fun attachedDocumentWithoutExplicitImageNounRoutesToTextInsteadOfHijackingActiveImage() {
        val docChar = characterAfterPhoto.copy(attachedDocuments = 1, attachedImages = 0)
        val docMain = mainAfterImage.copy(attachedDocuments = 1, attachedImages = 0)
        val docPhrases = listOf(
            "зроби такий же або зміни",
            "зроби такий же",
            "зміни дату і суму",
            "повтори цю структуру",
            "зроби ще один такий же PDF",
        )
        docPhrases.forEach { text ->
            val charRoute = MultimodalIntentRouter.route(text, docChar)
            assertEquals("character D6 «$text»", ImageIntent.TEXT_RESPONSE, charRoute.intent)
            assertFalse("character D6 needsModel «$text»", CharacterIntentDecisionPolicy.needsModel(charRoute, docChar, text, false, false))
            val mainRoute = MultimodalIntentRouter.route(text, docMain)
            assertEquals("main D6 «$text»", ImageIntent.TEXT_RESPONSE, mainRoute.intent)
        }
        // Explicit image request alongside a document still routes to image generation.
        assertEquals(ImageIntent.CHARACTER_PHOTO, intent("зроби фото", docChar))
        assertEquals(ImageIntent.GENERATE_IMAGE, intent("намалюй обкладинку", docMain))
    }

    @Test
    fun textReplayCommandsWorkInCharacterAndMainChatsIncludingAfterFailedImage() {
        val phrases = listOf("ще раз", "повтори", "повтори фото", "зроби знову", "зроби ще раз", "try again", "do it again")
        // In main chat with an active image (even when lastTurnWasImage is false).
        val mainOldImage = RouterContext(ConversationType.MAIN, hasActiveImage = true, lastTurnWasImage = false)
        phrases.forEach { p ->
            assertEquals("main active «$p»", ImageIntent.CONTINUE_IMAGE, intent(p, mainOldImage))
            assertTrue("main active direct «$p»", direct(p, mainOldImage))
            assertEquals("character active «$p»", ImageIntent.CHARACTER_PHOTO, intent(p, characterAfterPhoto))
            assertTrue("character active direct «$p»", direct(p, characterAfterPhoto))
        }
        // After a failed image attempt where hasActiveImage == false.
        val mainFailed = RouterContext(ConversationType.MAIN, hasActiveImage = false, lastImageFailed = true)
        val charFailed = RouterContext(ConversationType.CHARACTER, characterName = "Оксана", hasActiveImage = false, lastImageFailed = true)
        (phrases + listOf("перероби", "давай", "спробуй ще")).forEach { p ->
            assertEquals("main failed «$p»", ImageIntent.GENERATE_IMAGE, intent(p, mainFailed))
            assertTrue("main failed direct «$p»", direct(p, mainFailed))
            assertEquals("character failed «$p»", ImageIntent.CHARACTER_PHOTO, intent(p, charFailed))
            assertTrue("character failed direct «$p»", direct(p, charFailed))
        }
        // Generic request after failed image in character chat stays GENERATE_IMAGE.
        assertEquals(ImageIntent.GENERATE_IMAGE, intent("перероби логотип", charFailed))
        // Pure text chat without active/recent/failed image is never hijacked.
        (phrases + listOf("перероби", "давай")).forEach { p ->
            assertEquals("pure text main «$p»", ImageIntent.TEXT_RESPONSE, intent(p, main))
            if (p != "повтори фото") {
                assertEquals("pure text character «$p»", ImageIntent.TEXT_RESPONSE, intent(p, character))
            }
        }
        // Bare "повтори як на цьому фото" with attached image still works cleanly.
        val attached = character.copy(attachedImages = 1)
        assertEquals(ImageIntent.CHARACTER_PHOTO, intent("повтори як на цьому фото", attached))
        assertEquals(ImageIntent.GENERATE_IMAGE, intent("повтори як на цьому фото", main.copy(attachedImages = 1)))
    }

    @Test
    fun nonAddressFirstWordBeforeQuestionDoesNotHijackPhotoCommand() {
        val ctx = RouterContext(ConversationType.CHARACTER, characterName = "Character 5")
        assertEquals(
            ImageIntent.CHARACTER_PHOTO,
            intent("Красіва яка. Ляж на спину і покажи мені фото", ctx),
        )
    }

    @Test
    fun praiseCommentAfterPhotoDoesNotTriggerNewGeneration() {
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("Красиве фото", characterAfterPhoto))
        assertEquals(ImageIntent.TEXT_RESPONSE, intent("Гарне фото", characterAfterPhoto))
    }

    @Test
    fun pulledDownGarmentIsReconciledOutOfSceneClothingToPreventDoublePanties() {
        val scene = dev.flak.ai.domain.character.VisualScene(
            clothing = "oversized white t-shirt, black lace panties",
            action = "standing from behind with her panties pulled down around her thighs",
        )
        val reconciled = dev.flak.ai.domain.visual.reconcilePulledDownGarments(scene, "", "")
        assertFalse(reconciled.clothing.contains("panties"))
        assertTrue(reconciled.clothing.contains("oversized white t-shirt"))
    }

    /** RTE-01 (audit 9.5.0): «останні», "latest" and «попередній» alone meant an earlier image, and the question never reached a model. */
    @Test
    fun theLatestOfSomethingElseIsNoImageLookup() {
        listOf("Знайди останні новини про вибори", "Find the latest news about Tesla", "Show me the latest iPhone prices", "Покажи попередній варіант листа", "Покажи останні зміни в коді").forEach { text ->
            listOf(main, RouterContext(ConversationType.MAIN, hasActiveImage = true), character).forEach { assertNotEquals(text, ImageIntent.IMAGE_LOOKUP, intent(text, it)) }
            assertEquals(text, ImageIntent.TEXT_RESPONSE, intent(text, main))
        }
        listOf("Покажи останнє фото", "Знайди попереднє зображення", "show the latest photo").forEach { assertEquals(it, ImageIntent.IMAGE_LOOKUP, intent(it, mainAfterImage)) }
        assertEquals("right after an image the noun may be left out", ImageIntent.IMAGE_LOOKUP, intent("Покажи попереднє", mainAfterImage))
    }

    /** RTE-02: in a chat that had an image once, every «виправ», «додай», "fix" and "change" was a paid edit of it. */
    @Test
    fun aChangeOfSomethingElseIsNoImageEditThoughTheChatHasOne() {
        val imageEarlier = RouterContext(ConversationType.MAIN, hasActiveImage = true, lastTurnWasImage = false)
        fun paid(text: String, ctx: RouterContext) = MultimodalIntentRouter.route(text, ctx).let { it.direct && it.intent.isImage }
        listOf("Виправ помилку в коді", "Додай до списку молоко", "Fix this bug", "Change the tone to formal", "Use the latest Kotlin version and make it compile", "Зміни другий абзац")
            .forEach { assertFalse(it, paid(it, imageEarlier)) }
        assertEquals(ImageIntent.EDIT_IMAGE, intent("Зміни фон на цьому фото", imageEarlier))
        assertEquals(ImageIntent.EDIT_IMAGE, intent("Додай капелюх", mainAfterImage))
        assertFalse("the code is named right after an image too", paid("Виправ помилку в коді", mainAfterImage))
    }
}
