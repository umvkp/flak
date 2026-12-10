package dev.flak.ai

import dev.flak.ai.domain.visual.AdaptationMode
import dev.flak.ai.domain.visual.AttributeLock
import dev.flak.ai.domain.visual.ExplicitAttributes
import dev.flak.ai.domain.visual.FidelityMode
import dev.flak.ai.domain.visual.PromptAdapter
import dev.flak.ai.domain.visual.ReferenceBrief
import dev.flak.ai.domain.visual.ReferenceModes
import dev.flak.ai.domain.visual.ReferenceRole
import dev.flak.ai.domain.visual.Signals
import dev.flak.ai.domain.visual.StoredScene
import org.junit.Assert.*
import org.junit.Test

/** Attribute locking, reference modes and prompt adaptation rules (pure logic). */
class PromptFidelityTest {
    private val adult = Signals(adultStated = true, minorPossible = false, explicitContent = false)

    /** RTE-09 (audit 9.5.0): a place or light the user says no to is avoided, never set as the frame's place or light. */
    @Test
    fun aPlaceOrLightTheUserSaysNoToIsNotTheFrames() {
        listOf("Скинь фото, тільки не на кухні" to "home kitchen", "Фото не в спальні" to "bedroom", "Скинь фото не на дивані" to "on the couch").forEach { (text, place) ->
            val f = ExplicitAttributes.extract(text)
            assertEquals(text, "", f.scene)
            assertTrue("$text: ${f.avoid}", place in f.avoid)
        }
        val night = ExplicitAttributes.extract("Скинь фото, але не вночі")
        assertEquals("", night.lighting)
        assertTrue(night.avoid.toString(), "night" in night.avoid)
        val other = ExplicitAttributes.extract("Скинь фото не на кухні, а у спальні")
        assertEquals("bedroom", other.scene)
        assertTrue("home kitchen" in other.avoid)
        assertEquals("a place said plainly stays", "home kitchen", ExplicitAttributes.extract("Ні, на кухні").scene)
        val kept = dev.flak.ai.domain.visual.TurnConstraints.from("Скинь фото, тільки не на кухні").scene(dev.flak.ai.domain.character.VisualScene(location = "her bedroom"))
        assertEquals("the brief's own place stays", "her bedroom", kept.location)
    }

    @Test
    fun explicitAttributesAreReadFromTheLatestRequest() {
        val f = ExplicitAttributes.extract("зроби фото у білій майці і шортах на кухні вранці, з чашкою, по пояс")
        assertEquals(listOf("white sleeveless tank top, bare arms", "shorts"), f.outfit)
        assertEquals("home kitchen", f.scene)
        assertEquals("soft morning daylight", f.lighting)
        assertEquals("medium shot, waist-up", f.framing)
        assertEquals(listOf("a mug in hands"), f.props)
        assertTrue("drift opposites of a sleeveless top", f.avoid.containsAll(listOf("sweater", "hoodie", "cardigan", "jacket", "long sleeves")))
        assertTrue(f.avoid.contains("living room"))
        assertTrue(f.avoid.contains("evening lamp light"))
        assertFalse("never avoid what was asked", f.avoid.any { it.contains("tank") || it.contains("kitchen") })
    }

    @Test
    fun wordsInsideOtherWordsAreNotAttributes() {
        assertEquals("colour kept, no second \"shirt\"", listOf("red t-shirt"), ExplicitAttributes.extract("red t-shirt").outfit)
        assertTrue(ExplicitAttributes.extract("паркет на підлозі").scene.isBlank())
        assertEquals(listOf("sweater"), ExplicitAttributes.extract("tired, in a sweater").outfit)
    }

    @Test
    fun attachedPhotoIsIdentityOutfitSceneAndFramingUnlessTheUserSaysOtherwise() {
        assertEquals(ReferenceRole.FULL, ReferenceModes.of("покажи своє фото", characterHasOwnReferences = false))
        val withCanon = ReferenceModes.of("ось, покажи своє фото", characterHasOwnReferences = true)
        assertFalse("the character's own references keep the face", ReferenceRole.IDENTITY in withCanon)
        assertTrue(withCanon.containsAll(listOf(ReferenceRole.OUTFIT, ReferenceRole.SCENE, ReferenceRole.FRAMING, ReferenceRole.LIGHTING, ReferenceRole.PROPS)))
        assertEquals(listOf(ReferenceRole.IDENTITY), ReferenceModes.of("візьми лише обличчя", false))
        assertEquals(listOf(ReferenceRole.OUTFIT), ReferenceModes.of("одяг як на фото", true))
        assertTrue(ReferenceRole.IDENTITY in ReferenceModes.of("обличчя як на фото, це я", true))
    }

    @Test
    fun requestAndReferenceWinOverTheStoredSceneAndConversationFlavour() {
        val reference = ReferenceBrief(outfit = "light grey sleeveless tank top, short denim shorts", scene = "bright home kitchen", lighting = "soft daylight from a window", time = "morning", framing = "medium shot, knees up", pose = "standing, leaning on the counter", props = "white mug held in both hands")
        val stored = StoredScene(clothing = "oversized knit sweater", location = "couch in the living room", lighting = "warm evening lamp light", time = "evening")
        val lock = AttributeLock.build(ExplicitAttributes.extract("покажи своє фото"), reference, ReferenceRole.FULL - ReferenceRole.IDENTITY, stored, mood = "tired", strict = true)
        assertEquals("light grey sleeveless tank top, short denim shorts", lock.outfit)
        assertEquals("bright home kitchen", lock.scene)
        assertTrue(lock.lighting.contains("daylight"))
        assertEquals("medium shot, knees up", lock.framing)
        assertTrue(lock.props.contains("mug"))
        assertEquals("reference", lock.sources["outfit"])
        assertEquals("tired", lock.expression)
        assertTrue("old outfit named as not-this", lock.avoid.contains("oversized knit sweater"))
        assertTrue(lock.avoid.contains("couch in the living room"))
        assertTrue(lock.avoid.containsAll(listOf("warm evening lamp light", "evening")))
        assertTrue("strict: drift opposites", lock.avoid.contains("long sleeves"))

        // The latest request beats the reference (tank top requested, reference shows a dress).
        val requested = AttributeLock.build(ExplicitAttributes.extract("в майці"), reference.copy(outfit = "summer dress"), ReferenceRole.FULL, stored, "", strict = false)
        assertEquals("sleeveless tank top, bare arms", requested.outfit)
        assertEquals("user", requested.sources["outfit"])
    }

    @Test
    fun offSendsTheWordsAsWritten() {
        val p = "доросла жінка в майці, сексуально, на кухні"
        assertEquals(p, PromptAdapter.adapt(p, AdaptationMode.OFF, adult).adapted)
    }

    @Test
    fun safePreservesAdultStyleAndEveryExplicitAttribute() {
        val p = "доросла жінка у білій майці на кухні вдень, сексуально"
        val a = PromptAdapter.adapt(p, AdaptationMode.SAFE, Signals.of(p))
        assertFalse(a.changed)
        assertTrue(a.adapted.contains("сексуально"))
        for (kept in listOf("доросла жінка", "білій майці", "на кухні", "вдень")) assertTrue("kept: $kept", a.adapted.contains(kept))
        assertFalse(a.adapted.contains("sweater"))
        assertTrue(a.reasons.isEmpty())
    }

    @Test
    fun noAdultIsAssumedAndNothingSensualIsRephrasedWithoutAStatedAdult() {
        val p = "дівчина в майці, сексуально"
        val s = Signals.of(p)
        assertFalse(s.adultStated)
        val a = PromptAdapter.adapt(p, AdaptationMode.SAFE, s)
        assertEquals("passed as written, nothing added", p, a.adapted)
        assertFalse(a.adapted.contains("adult"))
    }

    @Test
    fun safeAndEnhancedNeverDowngradeAdultVisualIntent() {
        val requests = listOf(
            "доросла жінка, гаряче фото, акцент на фігурі",
            "adult woman, seductive pose, close framing",
            "доросла жінка, відвертий образ без доданого одягу",
            "adult woman, erotic atmosphere, RAW phone photo",
        )
        for (request in requests) for (mode in listOf(AdaptationMode.SAFE, AdaptationMode.ENHANCED)) {
            val adapted = PromptAdapter.adapt(request, mode, Signals.of(request))
            assertEquals("$mode must preserve the requested content", request, adapted.adapted)
        }
    }

    @Test
    fun signalsAreConservative() {
        assertTrue(Signals.of("школяр у формі").minorPossible)
        assertTrue(Signals.of("їй 15 років").minorPossible)
        assertTrue(Signals.of("Character 7, 27 років").adultStated)
        assertFalse("'пані' inside another word is not a statement", Signals.of("фото для компанії").adultStated)
        assertTrue(Signals.of("adult woman").adultStated)
        assertFalse(Signals.of("tasteful non-explicit styling").explicitContent)
        assertFalse("lingerie is clothing, not a porn label", Signals.of("доросла жінка в білизні").explicitContent)
        assertFalse("intimate mood alone is not explicit sex", Signals.of("adult woman, intimate mood").explicitContent)
    }

    @Test
    fun benignAdultWardrobeIsLockedInsteadOfReplacedByOldClothes() {
        assertEquals(listOf("lingerie"), ExplicitAttributes.extract("Тепер її в білизні").outfit)
        assertEquals(listOf("swimwear"), ExplicitAttributes.extract("Тепер її в купальнику").outfit)
        assertEquals(listOf("red dress"), ExplicitAttributes.extract("Зроби її в червоній сукні").outfit)
        assertTrue(ExplicitAttributes.extract("Тепер його без куртки").avoid.contains("jacket"))
    }

    /** No automatic second request after a refusal (docs/CONTENT_POLICY.md): the adaptation keeps the request whole. */
    @Test
    fun enhancedKeepsTheAdultRequestAsTyped() {
        val prompt = "Adult Mira in lingerie in the same kitchen, standing by the counter, waist-up photo"
        val first = PromptAdapter.adapt(prompt, AdaptationMode.ENHANCED, Signals.of(prompt))
        assertEquals(prompt, first.adapted)
        assertFalse(first.afterBlock)
    }

    @Test
    fun enhancedPreservesAdultWordingWithoutAnActualProviderRejection() {
        val lock = AttributeLock.build(ExplicitAttributes.extract("у білій майці на кухні вдень"), null, emptyList(), StoredScene(clothing = "sweater"), "", strict = true)
        val a = PromptAdapter.adapt("Adult woman at home, sexy candid photo", AdaptationMode.ENHANCED, adult, lock)
        assertEquals("Adult woman at home, sexy candid photo", a.adapted)
        assertFalse(a.adapted.contains("tasteful"))
        assertEquals("Adult woman at home, candid photo", PromptAdapter.adapt("Adult woman at home, candid photo", AdaptationMode.ENHANCED, adult, lock).adapted)
    }

    @Test
    fun referenceRequestsAreStrictByDefault() {
        assertEquals(FidelityMode.STRICT, FidelityMode.BALANCED.forReferences(true))
        assertEquals(FidelityMode.BALANCED, FidelityMode.BALANCED.forReferences(false))
        assertEquals(FidelityMode.CREATIVE, FidelityMode.CREATIVE.forReferences(true))
        assertEquals(AdaptationMode.SAFE, AdaptationMode.of(null))
        assertEquals(AdaptationMode.ENHANCED, AdaptationMode.of("STRONG"))
        assertEquals(AdaptationMode.OFF, AdaptationMode.effective("OFF", "SAFE"))
        assertEquals(AdaptationMode.ENHANCED, AdaptationMode.effective(null, "ENHANCED"))
        assertEquals(AdaptationMode.ENHANCED, AdaptationMode.effective("INHERIT_GLOBAL", "ENHANCED"))
        assertEquals(FidelityMode.BALANCED, FidelityMode.of(null))
    }

    /** Pixel 10, 2026-10-10: the request's own sweater, jeans, kitchen and windowsill were sent as «Do not show». */
    @Test
    fun whatThePhotoShowsIsNeverAlsoToAvoidWhateverWordsTheStoredSceneUsed() {
        val request = "ти сидиш на підвіконні на кухні, в сірому светрі оверсайз і синіх джинсах, тримаєш двома руками білу чашку кави, вечірнє тепле світло з вікна"
        val stored = StoredScene(clothing = "gray oversized sweater, blue jeans", location = "kitchen, sitting on the windowsill",
            posture = "seated on the windowsill, photographed from the side")
        val lock = AttributeLock.build(ExplicitAttributes.extract(request), null, emptyList(), stored, "", strict = false)
        listOf("sweater", "jeans", "kitchen", "windowsill").forEach { w -> assertTrue("$w is not avoided: ${lock.avoid}", lock.avoid.none { it.contains(w) }) }
        assertTrue("the kitchen's drift opposites stay: ${lock.avoid}", lock.avoid.containsAll(listOf("living room", "couch", "bedroom")))
        // A truly replaced detail is still named: a new outfit and place replace the old ones.
        val other = AttributeLock.build(ExplicitAttributes.extract("у білій сукні на балконі"), null, emptyList(), stored, "", strict = false)
        assertTrue("an old outfit that was replaced is avoided: ${other.avoid}", other.avoid.any { it.contains("sweater") })
        // A drift opposite unrelated to the photo stays: a tank top still avoids a sweater.
        val tank = AttributeLock.build(ExplicitAttributes.extract("у майці"), null, emptyList(), StoredScene(), "", strict = true)
        assertTrue(tank.avoid.contains("sweater"))
    }

    /**
     * IMG-93 and IMG-96, restored by IMG-117 (the 8.3.3 restore withdrew them): 09.11 12:34 the brief's own lingerie for this photo
     * came back as «Do not show: a matching bra and panties set»; «в цьому платті» put a bare «dress» in place of the brief's dress.
     */
    @Test fun theBriefsOwnOutfitForThisPhotoIsNeverReplaced() {
        val request = "Вже вдома? Скинь фото в білизні перед дзеркалом"
        val before = StoredScene(location = "inside a marshrutka")
        val thisFrame = StoredScene(clothing = "a matching bra and panties set in a soft everyday colour, sitting naturally on her body, nothing over them", location = "at home, in front of a full-length mirror")
        val lock = AttributeLock.build(ExplicitAttributes.extract(request), null, emptyList(), thisFrame, "", strict = false)
        assertEquals(thisFrame.clothing, lock.outfit)
        assertTrue(lock.avoid.toString(), lock.avoid.none { it.contains("bra") || it.contains("panties") || it.contains("nothing over them") || it.contains("sitting naturally") })
        // Another garment the request replaces is still «not this».
        val sweater = AttributeLock.build(ExplicitAttributes.extract(request), null, emptyList(), before.copy(clothing = "an oversized knit sweater"), "", strict = false)
        assertTrue(sweater.avoid.toString(), sweater.avoid.any { it.contains("sweater") })
        // A colour tells two dresses apart.
        assertTrue(dev.flak.ai.domain.visual.SameThing.covers("dress", "a knee-length grey slip dress"))
        assertFalse(dev.flak.ai.domain.visual.SameThing.covers("red dress", "a blue dress"))
    }

    /**
     * IMG-117 (iteration 1's verify): the brief's garment for this frame is the user's when FlaK's garment words say it is the same one,
     * with the colour the user said; another garment never replaces the user's.
     */
    @Test fun theBriefsGarmentIsTheUsersOnlyWhenItIsTheSameGarment() {
        val swim = ExplicitAttributes.extract("Скинь фото в купальнику")
        val bikini = StoredScene(clothing = "a black bikini", location = "by the pool")
        assertEquals("a black bikini", AttributeLock.build(swim, null, emptyList(), bikini, "", strict = false, fresh = "a black bikini").outfit)
        val dress = bikini.copy(clothing = "a light summer dress")
        val lock = AttributeLock.build(swim, null, emptyList(), dress, "", strict = false, fresh = "a light summer dress")
        assertEquals("swimwear", lock.outfit)
        assertTrue(lock.avoid.toString(), lock.avoid.any { it.contains("summer dress") })
        val both = AttributeLock.build(ExplicitAttributes.extract("Скинь фото в джинсах і футболці"), null, emptyList(), StoredScene(clothing = "a white t-shirt"), "",
            strict = false, fresh = "a white t-shirt")
        assertTrue(both.outfit, both.outfit.contains("jeans"))
        val red = ExplicitAttributes.extract("Скинь фото в червоній сукні").outfit
        assertFalse(ExplicitAttributes.sameGarments(red, "a blue silk dress, her shoulders covered"))
        assertTrue(ExplicitAttributes.sameGarments(red, "a red silk dress"))
        assertTrue(ExplicitAttributes.sameGarments(ExplicitAttributes.extract("Скинь у майці").outfit, "a white ribbed cotton camisole and denim shorts"))
    }

    /** IMG-117: a garment she does something to is what she wears, never the outfit asked for (folder 1, 15.10 19:20: «outfit: sweater»). */
    @Test fun aGarmentSheTakesOffOrLiftsIsNoOutfitAskedFor() {
        listOf("Зніми светр ще і зроби фото", "Підніми майку і зроби фото в повний зріст", "Задери футболку", "take off your hoodie", "Зніми ще светр").forEach {
            val found = ExplicitAttributes.extract(it)
            assertTrue("$it: $found", found.outfit.isEmpty())
            assertTrue("$it: $found", found.avoid.none { a -> a in setOf("sweater", "hoodie", "cardigan", "jacket", "long sleeves", "t-shirt") })
        }
        assertTrue(ExplicitAttributes.extract("Зніми з себе светр").outfit.isEmpty())
        // Other word orders (iteration 1's verify): up to three words between, said of her too.
        listOf("Зніми ще й светр", "Зніми нарешті цей светр", "Підніми свою білу майку", "Скинь фото, де ти знімаєш светр").forEach {
            assertTrue("$it: ${ExplicitAttributes.extract(it)}", ExplicitAttributes.extract(it).outfit.isEmpty())
        }
        assertEquals(listOf("dress"), ExplicitAttributes.extract("Скинь мені ще одне фото в сукні").outfit)
        assertEquals(listOf("sleeveless tank top, bare arms"), ExplicitAttributes.extract("Скинь мені швидко фото в майці").outfit)
        assertEquals(listOf("dress"), ExplicitAttributes.extract("Зніми фото в сукні").outfit)
        // A preposition between: she is sent or photographed in it, never takes it off (the independent verify).
        listOf("Скинь у купальнику", "Скинь в сукні", "Скидай в білизні", "Зніми в сукні", "Скидай у сорочці").forEach {
            assertTrue("$it: ${ExplicitAttributes.extract(it)}", ExplicitAttributes.extract(it).outfit.isNotEmpty())
        }
        assertEquals(listOf("sleeveless tank top, bare arms"), ExplicitAttributes.extract("Скинь фото в майці").outfit)
        assertEquals(listOf("sweater"), ExplicitAttributes.extract("Одягни светр і скинь фото").outfit)
        assertTrue(ExplicitAttributes.extract("скинь фото, тільки в майці замість светра").avoid.contains("sweater"))
    }
}
