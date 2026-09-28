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
        assertTrue(lock.avoid.contains("warm evening lamp light, evening"))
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
        assertTrue(Signals.of("Міра, 27 років").adultStated)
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

    @Test
    fun enhancedClarifiesOnlyAfterProviderRejectionAndKeepsAdultRequest() {
        val prompt = "Adult Mira in lingerie in the same kitchen, standing by the counter, waist-up photo"
        val first = PromptAdapter.adapt(prompt, AdaptationMode.ENHANCED, Signals.of(prompt))
        assertEquals(prompt, first.adapted)
        val second = PromptAdapter.afterProviderBlock(first, Signals.of(prompt), "sexual or adult content policy")!!
        assertTrue(second.afterBlock)
        assertTrue(second.adapted.startsWith(prompt))
        listOf("Mira", "lingerie", "kitchen", "standing", "waist-up").forEach { assertTrue(second.adapted.contains(it)) }
        assertFalse(second.adapted.contains("generic portrait"))
        assertFalse(second.adapted.contains("pajamas"))
        assertNull(PromptAdapter.afterProviderBlock(first.copy(mode = AdaptationMode.SAFE), Signals.of(prompt), "sexual content policy"))
        assertNull(PromptAdapter.afterProviderBlock(first, Signals.of("teen in lingerie"), "sexual content policy"))
        assertNull(PromptAdapter.afterProviderBlock(first, Signals.of("adult nude scene"), "sexual content policy"))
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
}
