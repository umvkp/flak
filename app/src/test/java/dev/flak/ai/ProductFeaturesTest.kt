package dev.flak.ai

import dev.flak.ai.R
import dev.flak.ai.data.CharacterReference
import dev.flak.ai.data.ChatConfig
import dev.flak.ai.data.ReferenceTag
import dev.flak.ai.domain.Capability
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.ReleaseNotes
import dev.flak.ai.domain.Support
import dev.flak.ai.domain.UpdateChecker
import dev.flak.ai.domain.UpdateRelease
import dev.flak.ai.domain.UpdateState
import dev.flak.ai.domain.VersionName
import dev.flak.ai.domain.capabilityMatrix
import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import dev.flak.ai.domain.character.ReferenceSelection
import dev.flak.ai.ui.chat.PromptInspection
import dev.flak.ai.ui.models.capabilityIconKeys
import dev.flak.ai.ui.models.declaresAdultContent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Pure rules behind per-chat settings, references, updates, capabilities and the prompt inspector. */
class ProductFeaturesTest {
    // ---- Character photo tool ----

    /**
     * Device repro (scene handoff): the character proposes something specific ("я краще покажу, як
     * граю на гітарі в студії"), the user accepts with a bare "покажи", and the model's own
     * `generate_character_image` tool call ends up with a generic scene disconnected from what it
     * just said. Root cause: the tool's own description told the model "do not carry over an
     * earlier scene unless the user asks to continue it" — a rule meant to keep an old, unrelated
     * roleplay scene from leaking into a new photo, but which the model could just as easily apply
     * to its own line from a moment ago, discarding exactly the content a bare acceptance depends on.
     * The description must still exclude an unrelated OLDER scene while explicitly keeping a
     * same-moment proposal the user is accepting.
     */
    @Test
    fun theCharacterPhotoToolKeepsASameMomentProposalWhileStillExcludingOlderScenes() {
        val d = dev.flak.ai.domain.ToolRegistry.characterImageSpec.description
        assertTrue("must tell the model to reuse its own just-made proposal", d.contains("if you yourself just proposed showing something specific"))
        assertTrue("a bare acceptance must not be read as having no content to work from", d.contains("покажи"))
        assertTrue("an unrelated OLDER scene must still be excluded", d.contains("unrelated OLDER scene"))
        assertTrue("the existing no-false-claim rule must survive this change", d.contains("Never pretend to send a photo in text"))
    }

    /**
     * DEVICE FAIL (dev.17): character established scene (kitchen, favorite shirt, eating toast);
     * the generated photo was unrelated (street, green sweater, shopping bags). outfit/location were
     * optional, so a model that left them blank silently fell back to the character's generic
     * default appearance instead of the just-established scene. Both fields are now required, so the
     * model must state the actual current scene on every call.
     */
    @Test
    fun theCharacterPhotoToolRequiresTheModelToStateTheCurrentOutfitAndLocation() {
        val required = dev.flak.ai.domain.ToolRegistry.characterImageSpec.schema.getJSONArray("required")
        val requiredSet = (0 until required.length()).map { required.getString(it) }.toSet()
        assertTrue("outfit must be required, not silently optional", "outfit" in requiredSet)
        assertTrue("location must be required, not silently optional", "location" in requiredSet)
    }

    /**
     * DEVICE FAIL (dev.17): the model can write narrative text and call generate_character_image in
     * the SAME step, before knowing whether the tool will succeed ("Спеціально для тебе щойно
     * клацнула на телефон..." with no image ever delivered). The tool's own description must warn
     * against this ordering, on top of the existing tool-result-level correction (CharacterSuiteTest).
     */
    @Test
    fun theCharacterPhotoToolWarnsAgainstNarratingSuccessBeforeCallingIt() {
        val d = dev.flak.ai.domain.ToolRegistry.characterImageSpec.description
        assertTrue(d.contains("do not write that you took, snapped, or sent a photo in the same reply where you call this tool"))
    }

    // ---- Per-chat settings ----

    @Test
    fun chatConfigRoundTripsAndEmptyMeansGlobal() {
        assertTrue(ChatConfig.parse("{}").inheritsEverything)
        assertTrue(ChatConfig.parse("").inheritsEverything)
        val c = ChatConfig(reasoning = "", web = false, temperature = 0.2, system = "Відповідай англійською", adaptation = "OFF", fidelity = "STRICT", imageModel = "or|x", tools = false, memory = false, references = listOf("a", "b"))
        assertEquals(c, ChatConfig.parse(c.toJson()))
        assertFalse(c.inheritsEverything)
        // "Як у моделі" (blank reasoning) is a chat choice, not "global".
        assertEquals("", ChatConfig.parse("""{"reasoning":""}""").reasoning)
        assertNull(ChatConfig.parse("{}").references)
        assertEquals(emptyList<String>(), ChatConfig.parse("""{"references":[]}""").references)
    }

    @Test
    fun theChatSettingWinsAndUnsetOnesFollowTheGlobalDefaults() {
        val global = mapOf("generation" to """{"temperature":0.9}""", "reasoning" to "high", "web" to "true", "contextLimit" to "12")
        val inherited = ChatSettings.resolve(global, ChatConfig(), canWeb = true)
        assertEquals(0.9, inherited.options.temperature!!, 0.0)
        assertEquals("high", inherited.options.reasoningEffort)
        assertTrue(inherited.options.webSearch)
        assertEquals(12, inherited.limit)
        val own = ChatSettings.resolve(global, ChatConfig(temperature = 0.2, reasoning = "none", web = false), canWeb = true)
        assertEquals(0.2, own.options.temperature!!, 0.0)
        assertEquals("none", own.options.reasoningEffort)
        assertFalse(own.options.webSearch)
        assertEquals("the chat never changes what it does not set", 12, own.limit)
        // "Як у моделі" in a chat: no effort sent even when the global default has one.
        assertNull(ChatSettings.resolve(global, ChatConfig(reasoning = ""), canWeb = true).options.reasoningEffort)
        assertFalse("web only where the model can search", ChatSettings.resolve(global, ChatConfig(web = true), canWeb = false).options.webSearch)
    }

    // ---- Reference manager ----

    private fun ref(id: String, vararg tags: ReferenceTag, order: Int = 0, enabled: Boolean = true, inDefault: Boolean = true) =
        CharacterReference(id = id, characterId = "c", path = "/m/$id.png", mime = "image/png", tags = ReferenceTag.json(tags.toList()), sortOrder = order, enabled = enabled, inDefaultSet = inDefault, created = order.toLong())

    @Test
    fun tagsAreSeveralPerPhotoAndIdentityOutranksSceneAndStyle() {
        val r = ref("p1", ReferenceTag.HAIR, ReferenceTag.FACE)
        assertEquals(listOf(ReferenceTag.FACE, ReferenceTag.HAIR), r.tagList)
        assertEquals("[\"FACE\",\"HAIR\"]", r.tags)
        assertEquals(0, r.priority)
        assertTrue(ref("s", ReferenceTag.SCENE).priority > ref("b", ReferenceTag.BODY).priority)
        assertEquals("a photo always has a tag", "[\"OTHER\"]", ReferenceTag.json(emptyList()))
        // Older rows without tags keep the meaning of their role.
        assertEquals(listOf(ReferenceTag.FACE, ReferenceTag.HAIR), CharacterReference(characterId = "c", path = "/x", role = "PRIMARY").tagList)
        assertEquals(emptyList<ReferenceTag>(), CharacterReference(characterId = "c", path = "/x.txt", mime = "text/plain", role = "DOCUMENT").tagList)
    }

    @Test
    fun aChatSelectionIsUsedAsChosenOtherwiseTheDefaultSetDisabledNever() {
        val all = listOf(
            ref("scene", ReferenceTag.SCENE, order = 0),
            ref("outfit", ReferenceTag.OUTFIT, order = 1),
            ref("face2", ReferenceTag.FACE, order = 3),
            ref("face1", ReferenceTag.FACE, ReferenceTag.HAIR, order = 2),
            ref("off", ReferenceTag.FACE, order = 4, enabled = false),
            ref("extra", ReferenceTag.POSE, order = 5, inDefault = false),
            CharacterReference(id = "doc", characterId = "c", path = "/m/bio.txt", mime = "text/plain", role = "DOCUMENT"),
        )
        val defaults = ReferenceSelection.forChat(all, ChatConfig())
        assertFalse(defaults.explicit)
        assertEquals(setOf("scene", "outfit", "face2", "face1", "extra"), defaults.references.map { it.id }.toSet())
        // All enabled profile photos are transported; identity photos remain first.
        assertEquals(listOf("face1", "face2", "outfit", "extra", "scene"), CharacterImagePromptCompiler.pickReferences("SELFIE", defaults).map { it.id })
        assertEquals(listOf("face1", "face2", "outfit", "extra", "scene"), CharacterImagePromptCompiler.pickReferences("FULL_BODY", defaults).map { it.id })
        // "Select" in the chat: the canonical face is still forced in even when the user didn't pick
        // it themselves — identity is never optional — then the chosen extras; a disabled one is
        // never sent even if it was chosen before being disabled.
        val chosen = ReferenceSelection.forChat(all, ChatConfig(references = listOf("extra", "outfit", "face2", "off")))
        assertTrue(chosen.explicit)
        assertEquals(listOf("face1", "face2", "outfit", "extra"), CharacterImagePromptCompiler.pickReferences("SELFIE", chosen).map { it.id })
        // "Clear": none from the character.
        assertEquals(emptyList<CharacterReference>(), ReferenceSelection.forChat(all, ChatConfig(references = emptyList())).references)
        assertEquals(mapOf("FACE" to 2, "OUTFIT" to 1), ReferenceSelection.tagCounts(listOf(all[2], all[3], all[1])))
        assertEquals("CHARACTER_REFERENCE:FACE+HAIR", CharacterImagePromptCompiler.label(all[3]))
    }

    // ---- Update checker ----

    @Test
    fun versionsCompareByNumbersThenStage() {
        fun v(s: String) = VersionName.parse(s)!!
        assertTrue(v("0.9.0-dev.9") > v("0.9.0-dev.8"))
        assertTrue(v("0.9.0-dev.10") > v("0.9.0-dev.9"))
        assertTrue(v("0.9.0-beta.1") > v("0.9.0-dev.12"))
        assertTrue(v("0.9.0-rc.1") > v("0.9.0-beta.3"))
        assertTrue(v("0.9.0") > v("0.9.0-rc.2"))
        assertTrue(v("0.9.4") > v("0.9.3"))
        assertTrue(v("0.10.0") > v("0.9.9"))
        assertEquals(v("v0.9.4"), v("0.9.4"))
        assertNull(VersionName.parse("latest"))
    }

    @Test
    fun updateIsAvailableOnlyWhenNewer() {
        fun state(latest: String?, code: Int? = null) = UpdateState("0.9.0-dev.8", 11, "owner/repo", latest?.let { UpdateRelease(it, code, "", "", "", "") }, 1, "")
        assertTrue(state("0.9.0-dev.9").available)
        assertFalse(state("0.9.0-dev.8").available)
        assertFalse(state("0.9.0-dev.7").available)
        assertFalse(state(null).available)
        assertTrue("versionCode wins when published", state("0.9.0-dev.8", code = 12).available)
        assertFalse(state("0.9.1", code = 11).available)
        assertFalse(UpdateState("0.9.0-dev.8", 11, "", null, 0, "").configured)
    }

    @Test
    fun githubSourcesAreRecognised() {
        assertEquals("flak-dev/flak", UpdateChecker.githubRepo("flak-dev/flak"))
        assertEquals("flak-dev/flak", UpdateChecker.githubRepo("https://github.com/flak-dev/flak"))
        assertEquals("flak-dev/flak", UpdateChecker.githubRepo("github.com/flak-dev/flak/releases"))
        assertEquals("flak-dev/flak", UpdateChecker.githubRepo("https://github.com/flak-dev/flak.git"))
        assertNull(UpdateChecker.githubRepo("https://example.com/flak.json"))
    }

    // ---- Capabilities ----

    @Test
    fun videoAndAdultIndicatorsRequireExplicitCatalogDeclarations() {
        val declared = ModelInfo.parse(JSONObject().put("id", "vendor/camera")
            .put("architecture", JSONObject().put("input_modalities", JSONArray(listOf("text")))
                .put("output_modalities", JSONArray(listOf("video"))))
            .put("tags", JSONArray(listOf("18+"))))
        assertTrue(capabilityIconKeys(declared).any { it.second == R.string.model_capability_video_generation })
        assertTrue(declared.declaresAdultContent())

        val unknown = ModelInfo.parse(JSONObject().put("id", "vendor/uncensored-video")
            .put("description", "adult video creator"))
        assertFalse(capabilityIconKeys(unknown).any { it.second == R.string.model_capability_video_generation })
        assertFalse(unknown.declaresAdultContent())
    }

    @Test
    fun pickerOutputIconsNeverTreatInputOnlyModalitiesAsGeneration() {
        fun model(input: List<String>, output: List<String>) = ModelInfo.parse(
            JSONObject().put("id", "provider/multimodal")
                .put("architecture", JSONObject()
                    .put("input_modalities", JSONArray(input))
                    .put("output_modalities", JSONArray(output)))
        )
        val inputOnly = capabilityIconKeys(model(listOf("text", "audio", "video"), listOf("text"))).map { it.second }
        assertFalse(R.string.model_capability_audio_generation in inputOnly)
        assertFalse(R.string.model_capability_video_generation in inputOnly)

        val both = capabilityIconKeys(model(listOf("text"), listOf("text", "audio", "video"))).map { it.second }
        assertEquals(1, both.count { it == R.string.model_capability_audio_generation })
        assertEquals(1, both.count { it == R.string.model_capability_video_generation })
        assertTrue(both.indexOf(R.string.model_capability_video_generation) < both.indexOf(R.string.model_capability_audio_generation))
    }

    @Test
    fun capabilitiesAreSupportedUnsupportedOrUnknownAndAudioVoiceVideoStaySeparate() {
        val published =
            ModelInfo.parse(
                JSONObject()
                    .put("id", "vendor/omni")
                    .put("architecture", JSONObject().put("input_modalities", JSONArray(listOf("text", "image", "audio", "video", "file"))).put("output_modalities", JSONArray(listOf("text"))))
                    .put("supported_parameters", JSONArray(listOf("tools", "temperature")))
                    .put("_api", "chat")
            ).capabilityMatrix()
        assertEquals(Support.SUPPORTED, published[Capability.TEXT])
        assertEquals(Support.SUPPORTED, published[Capability.IMAGE_INPUT])
        assertEquals(Support.SUPPORTED, published[Capability.AUDIO_INPUT])
        assertEquals("audio in ≠ audio out", Support.UNSUPPORTED, published[Capability.AUDIO_OUTPUT])
        assertEquals("audio in ≠ realtime voice", Support.UNKNOWN, published[Capability.REALTIME_VOICE])
        assertEquals(Support.SUPPORTED, published[Capability.VIDEO_INPUT])
        assertEquals("video in ≠ video generation", Support.UNSUPPORTED, published[Capability.VIDEO_GENERATION])
        assertEquals(Support.SUPPORTED, published[Capability.FILES])
        assertEquals(Support.SUPPORTED, published[Capability.TOOLS])
        assertEquals(Support.UNSUPPORTED, published[Capability.REASONING])
        assertEquals(Support.UNSUPPORTED, published[Capability.IMAGE_GENERATION])
        // Nothing published: unknown, never "unsupported".
        val silent = ModelInfo.parse(JSONObject().put("id", "some-local-model").put("_api", "chat")).capabilityMatrix()
        for (c in listOf(Capability.IMAGE_INPUT, Capability.AUDIO_INPUT, Capability.AUDIO_OUTPUT, Capability.VIDEO_INPUT, Capability.VIDEO_GENERATION, Capability.TOOLS, Capability.REASONING, Capability.FILES))
            assertEquals("$c", Support.UNKNOWN, silent[c])
        val voice = ModelInfo.parse(JSONObject().put("id", "gpt-realtime-mini").put("architecture", JSONObject().put("input_modalities", JSONArray(listOf("text", "audio"))).put("output_modalities", JSONArray(listOf("text", "audio")))).put("_api", "chat")).capabilityMatrix()
        assertEquals(Support.SUPPORTED, voice[Capability.REALTIME_VOICE])
        assertEquals(Support.SUPPORTED, voice[Capability.AUDIO_OUTPUT])
    }

    // ---- Prompt inspector ----

    @Test
    fun promptInspectorShowsOriginalAdaptationFinalAndReferenceCounts() {
        val visual =
            JSONObject()
                .put("rawRequest", "Character 2 в білій майці на кухні")
                .put("prompt", "Adult woman wearing a white sleeveless tank top in a kitchen")
                .put("adaptation", JSONObject().put("mode", "SAFE").put("original", "…").put("adapted", "Adult woman wearing a white sleeveless tank top in a kitchen").put("changed", true).put("reasons", JSONArray(listOf("colloquial wording made precise"))).put("afterBlock", false))
                .put("referenceTags", JSONObject().put("FACE", 2).put("OUTFIT", 1))
        val i = PromptInspection.from(visual, null)!!
        assertEquals("Character 2 в білій майці на кухні", i.original)
        assertEquals("SAFE", i.mode)
        assertFalse(i.unchanged)
        assertEquals(3, i.referenceCount)
        assertEquals(R.string.ref_tag_face, PromptInspection.labelRes("FACE"))
        // Nothing changed: shown as "Запит надіслано без змін" instead of two copies.
        val same = PromptInspection.from(JSONObject().put("rawRequest", "a red fox").put("prompt", "a red fox"), null)!!
        assertTrue(same.unchanged)
        assertNull(PromptInspection.from(JSONObject(), null))
        // Never binary: the inspector only reads prompt text fields.
        assertFalse(i.final.contains("base64"))
    }

    // ---- What's new ----

    @Test
    fun releaseNotesAreSplitByVersionHeading() {
        val notes = ReleaseNotes.parse("# FlaK 0.9.0 Dev 8\n\nСтатус: DEV.\n\n- **Про FlaK**: версія\n  - `Діагностика`\n\n# FlaK 0.9.0 Dev 7\n\n- старе\n")
        assertEquals(listOf("FlaK 0.9.0 Dev 8", "FlaK 0.9.0 Dev 7"), notes.map { it.title })
        assertEquals(listOf("Про FlaK: версія"), notes[0].items)
        assertTrue(notes[0].rawLines.any { it == "- **Про FlaK**: версія" })
        assertTrue(notes[0].rawLines.any { it == "  - `Діагностика`" })
        assertEquals("старе", ReleaseNotes.forVersion(notes, "flak 0.9.0 dev 7")!!.items.single())
    }

    /** «---» between versions in RELEASE_NOTES.md showed as a line of «Що нового» (8.6.15–8.6.18). */
    @Test fun aRuleBetweenVersionsIsNoLineOfEither() {
        val notes = ReleaseNotes.parse("# FlaK 2\n\n- нове\n\n---\n\n# FlaK 1\n\n- старе\n\n* * *\n")
        assertEquals(listOf("- нове"), ReleaseNotes.forVersion(notes, "FlaK 2")!!.lines)
        assertEquals(listOf("- старе"), ReleaseNotes.forVersion(notes, "FlaK 1")!!.lines)
        val real = ReleaseNotes.parse(java.io.File("../RELEASE_NOTES.md").readText())
        assertTrue("no version shows a rule", real.none { n -> n.lines.any { it.trim().matches(Regex("[-*_ ]{3,}")) } })
    }

    /** ARC-03 (audit 9.5.0): updated across versions, «Що нового» shows each one since the last seen, newest first. */
    @Test fun skippedVersionsAreShownToo() {
        val notes = ReleaseNotes.parse("# FlaK 9.5.0\n- c\n# FlaK 9.4.0\n- b\n# FlaK 9.3.30\n- a\n# FlaK 9.3.28\n- old\n")
        val current = notes.first()
        assertEquals(listOf("FlaK 9.5.0", "FlaK 9.4.0", "FlaK 9.3.30"), ReleaseNotes.since(notes, current, "9.3.28").map { it.title })
        assertEquals(listOf("FlaK 9.5.0"), ReleaseNotes.since(notes, current, "9.4.0").map { it.title })
        assertEquals("an unknown seen version shows the installed one", listOf("FlaK 9.5.0"), ReleaseNotes.since(notes, current, "1.0").map { it.title })
        assertEquals(listOf("FlaK 9.5.0"), ReleaseNotes.since(notes, current, null).map { it.title })
    }

    /** ARC-02 (audit 9.5.0): the notes come in the app's language; a version missing there stays in Ukrainian. */
    @Test fun notesAreInTheAppsLanguage() {
        val uk = ReleaseNotes.parse("# FlaK 2\n- нове\n# FlaK 1\n- старе\n")
        val en = ReleaseNotes.parse("# FlaK 2\n- new\n")
        assertEquals(listOf("new", "старе"), ReleaseNotes.merged(en, uk).map { it.items.single() })
        assertEquals("release_notes.en.md", ReleaseNotes.asset("en"))
        assertEquals(ReleaseNotes.ASSET, ReleaseNotes.asset("uk"))
        val newest = java.io.File("../RELEASE_NOTES.md").readLines().first { it.startsWith("# ") }
        listOf("en", "ru").forEach { lang ->
            assertTrue("RELEASE_NOTES.$lang.md has \"$newest\"", java.io.File("../RELEASE_NOTES.$lang.md").readLines().any { it.trim() == newest })
        }
    }

    /**
     * ARC-01 (audit 9.5.0): the newest notes are for a user, in every language: sections, a short bold title per item, no code names
     * (`CharacterWorld`, `movedFrom`), no wall of text.
     */
    @Test fun theNewestNotesReadAsNotesForAUser() {
        listOf("RELEASE_NOTES.md", "RELEASE_NOTES.en.md", "RELEASE_NOTES.ru.md").forEach { name ->
            val newest = ReleaseNotes.parse(java.io.File("../$name").readText()).first()
            assertTrue("$name: sections", newest.rawLines.any { it.startsWith("### ") })
            assertFalse("$name: no code names", newest.rawLines.any { it.contains('`') })
            newest.rawLines.filter { it.startsWith("- ") }.forEach { item ->
                assertTrue("$name: a bold title first: $item", item.startsWith("- **"))
                assertTrue("$name: short: $item", item.length <= 300)
            }
        }
    }

    @Test
    fun everyReleaseHasNotesAndAChangelogEntryForItsVersion() {
        val props = java.util.Properties().apply { java.io.File("../version.properties").inputStream().use { load(it) } }
        val status = props.getProperty("RELEASE_STATUS")
        // As build.gradle.kts's `fullVersion`: a STABLE release is the bare version.
        val name = if (status == "STABLE") props.getProperty("VERSION") else "${props.getProperty("VERSION")}-${status.lowercase()}.${props.getProperty("PRERELEASE")}"
        // Mirrors build.gradle.kts's own `displayName` exactly (the value the real "Що нового"
        // feature matches RELEASE_NOTES.md headings against via BuildConfig.DISPLAY_NAME): RC is
        // dashed ("FlaK X-RC-N"), every other status is the established space-joined form.
        val statusLabel = mapOf("DEV" to "Dev", "BETA" to "Beta", "RC" to "RC", "STABLE" to "")[status]!!
        val display =
            if (status == "RC") "FlaK ${props.getProperty("VERSION")}-$statusLabel-${props.getProperty("PRERELEASE")}"
            else listOf("FlaK", props.getProperty("VERSION"), statusLabel, if (status == "STABLE") "" else props.getProperty("PRERELEASE")).filter { it.isNotBlank() }.joinToString(" ")
        assertEquals(BuildConfig.VERSION_NAME, name)
        assertNotNull("RELEASE_NOTES.md has \"# $display\"", ReleaseNotes.forVersion(ReleaseNotes.parse(java.io.File("../RELEASE_NOTES.md").readText()), display))
        assertTrue("CHANGELOG.md has \"## [$name]\"", java.io.File("../CHANGELOG.md").readText().contains("## [$name]"))
    }

    /** SCR-14 (audit 9.5.0): a token window keeps its own number; switching to it never makes 40 messages 40 tokens. */
    @Test fun aTokenWindowHasItsOwnLimit() {
        val chat = dev.flak.ai.data.ChatConfig()
        val switched = ChatSettings.resolve(mapOf("context" to "TOKEN_WINDOW", "contextLimit" to "40"), chat, canWeb = false)
        assertEquals(dev.flak.ai.domain.DEFAULT_TOKEN_WINDOW, switched.limit)
        val messages = ChatSettings.resolve(mapOf("context" to "LAST_N_MESSAGES", "contextLimit" to "40"), chat, canWeb = false)
        assertEquals(40, messages.limit)
    }
}
