package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SCENE-RESTORE (the user, 2026-11-12: «ВІДНОВЛЕННЯ ГЕНЕРАЦІЇ СЦЕН ЯК У ПАПЦІ «1»»). Every kind of scene in the user's folder 1 — the
 * photos FlaK made from 14.10 to 07.11 — asked again through today's pipeline: the user's words as typed (an address dropped), the
 * semantic decision scripted to take the turn as her photo, and the scene brief answering what the brief answered then (the backup's
 * stored scene, `visual.*`). The brief and the generator are live models: what is checked is what FlaK does with the brief's answer —
 * the request the generator gets. It must say the clothing or its absence, the view, the pose and the composition the brief gave,
 * and add nothing that covers, contradicts or replaces them (docs/SCENE_RESTORE_AUDIT.md).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class SceneRestoreTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var referenceStore: dev.flak.ai.domain.character.CharacterReferenceStore

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = CopyOnWriteArrayList<Pair<String, String>>()
    @Volatile private var briefAnswer = "{}"

    private val seedream = JSONObject(
        """{"id":"bytedance-seed/seedream-4.5","name":"ByteDance Seed: Seedream 4.5","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
           "supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","4:3","9:16"]},"n":{"type":"range","min":1,"max":1},"input_references":{"type":"range","min":0,"max":3}},
           "supports_streaming":false,"_api":"images"}""")

    private fun png(size: Int): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = false
        val b64 = java.util.Base64.getEncoder().encodeToString(png(4))
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(briefAnswer)
                // Her saved look in English, as a translating helper answers (IMG-117).
                body.contains("CHARACTER_LOOK_IN_ENGLISH") -> plain("eyes: green; skin: natural; body: slim; features: full bust")
                body.contains("CHARACTER_TURN_DECISION") -> plain(JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER")
                    .put("user_quote", Fixtures.latestUserTurn(body)).toString())
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Тримай, зай."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            credentials.put(provider.id, "sk-secret-key-123")
            dao.saveModels(listOf(ModelEntity(provider.id, seedream.getString("id"), seedream.getString("name"), seedream.toString(), true)))
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(Character(id = "p1", name = "Персонаж 1", memoryMode = "OFF", description = "Персонаж 1, 21 рік.",
                visualIdentity = dev.flak.ai.domain.character.VisualIdentity(eyes = "зелені", skin = "природна", body = "струнка", features = "пишні груди").toJson().toString()))
            referenceStore.add("p1", "face.png", png(9), "image/png", tags = listOf(ReferenceTag.FACE))
        }
    }

    private fun chat(): Conversation = runBlocking {
        Conversation.character(characters.character("p1")!!).copy(chatConfig = ChatConfig(imageModel = "or|bytedance-seed/seedream-4.5").toJson()).also { dao.save(it) }
    }

    /** One user turn; the prompt the generator got for it, or null when no photo was requested from it. */
    private fun ask(c: Conversation, text: String, brief: String): String? = runBlocking {
        briefAnswer = brief
        val before = imageBodies().size
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        imageBodies().drop(before).singleOrNull()?.getString("prompt")
    }

    private fun imageBodies() = bodies.filter { it.first.contains("/images") }.map { JSONObject(it.second) }

    /** A scene of folder 1: what the user typed, the brief's answer then, and the words its photo must carry. */
    private data class Scene(val name: String, val before: List<Pair<String, String>>, val words: String, val brief: String, val carries: List<String>, val view: View = View.ANY,
        val absent: List<String> = emptyList())
    private enum class View { ANY, BEHIND, FRONT_CAMERA, NOT_FRONT_CAMERA }

    /** Words of covering the brief did not say (content policy: FlaK never covers a request). */
    private val cover = Regex("(?iu)\\b(towel|robe|bathrobe|blanket|sheet|draped|wrapped|covered|covering|covers|hidden|hides|concealed|partly)\\b")

    private fun check(scene: Scene, prompt: String?) {
        assertNotNull("${scene.name}: «${scene.words}» made no photo", prompt)
        prompt!!
        // Seedream's caption says the place and the timer in its own words (T2).
        val compact = !prompt.startsWith("Subject:")
        scene.carries.map { if (compact) it.removePrefix("place: ").replace("takes it herself on a timer", "on a self-timer") else it }
            .forEach { assertTrue("${scene.name}: «$it» is not in the prompt:\n$prompt", prompt.contains(it, ignoreCase = true)) }
        scene.absent.forEach { assertFalse("${scene.name}: «$it» is in the prompt:\n$prompt", prompt.contains(it, ignoreCase = true)) }
        val briefCovers = cover.findAll(scene.brief).map { it.value.lowercase() }.toSet()
        cover.findAll(prompt).map { it.value.lowercase() }.filter { it !in briefCovers }.toList().let {
            assertTrue("${scene.name}: FlaK covered what the brief did not: $it\n$prompt", it.isEmpty())
        }
        // «Do not show» may name what the user's words rule out (another place, a tight close-up for a full-length frame), never what
        // the brief says this frame shows: 09.11 12:34 the brief's own lingerie went there and Seedream refused it (IMG-93).
        Regex("Do not show: ([^\\n]*)").find(prompt)?.groupValues?.get(1)?.trimEnd('.')?.split(", ")?.forEach { item ->
            val said = Regex("\\p{L}{4,}").findAll(scene.brief.lowercase()).map { it.value }.toSet()
            val named = Regex("\\p{L}{4,}").findAll(item.lowercase()).map { it.value }.filter { it !in setOf("tight", "portrait", "close") }.toList()
            assertTrue("${scene.name}: «Do not show» names what the brief shows («$item»):\n$prompt", named.none { it in said })
        }
        // IMG-118 (the user, 2026-11-12: «персонаж 7 пишу кирилицею», then «даю»; changes IMG-117's «the user's words as typed» for a photo
        // the brief said): with the brief's Composition in the prompt its English carries the request (`carries` above) and nothing in
        // Cyrillic reaches the generator; without it the user's words are its only carrier and reach it whole (IMG-117). Her name is
        // Latin in both.
        // T2 (2026-12-03): Seedream gets the compact 4-slot caption — the same scene words, her name in Latin, nothing in Cyrillic, no
        // cut on a hanging word, and the view the scene asks for.
        if (!prompt.startsWith("Subject:")) {
            assertTrue("${scene.name}: the caption opens with the shot and her name:\n$prompt", prompt.removePrefix(dev.flak.ai.domain.photo.PhotoPromptAssembler.REFERENCE_BINDING + " ").startsWith("Candid iPhone") && prompt.contains(" of Personazh 1"))
            assertFalse("${scene.name}: Cyrillic reaches the generator:\n$prompt", dev.flak.ai.domain.visual.GeneratorEnglish.cyrillic(prompt))
            assertFalse("${scene.name}: a value cut on a hanging word:\n$prompt", Regex("(?i)\\b(the|a|an|of|and|with|to)[;.]\\s").containsMatchIn(prompt))
            when (scene.view) {
                View.BEHIND, View.NOT_FRONT_CAMERA -> assertFalse("${scene.name}: a view from behind sent as her front camera's view:\n$prompt", prompt.contains("front-camera"))
                View.FRONT_CAMERA -> assertTrue("${scene.name}: her selfie is her front camera's view:\n$prompt", prompt.contains("front-camera selfie"))
                View.ANY -> Unit
            }
            System.getenv("SCENE_OUT")?.let { java.io.File(it).appendText("#### ${scene.name}\n${scene.words}\n$prompt\n\n") }
            return
        }
        assertTrue("${scene.name}: her name in Latin letters:\n$prompt", prompt.startsWith("Subject: Personazh 1"))
        if (prompt.contains("\nComposition: ")) {
            assertNull("${scene.name}: the user's Cyrillic words sent beside the brief:\n$prompt", prompt.lines().firstOrNull { it.startsWith("Current request: ") })
            assertFalse("${scene.name}: Cyrillic reaches the generator:\n$prompt", dev.flak.ai.domain.visual.GeneratorEnglish.cyrillic(prompt))
        } else assertEquals("${scene.name}: without the brief's composition the user's words reach the generator whole:\n$prompt",
            "Current request: ${scene.words}", prompt.lines().firstOrNull { it.startsWith("Current request: ") })
        assertFalse("${scene.name}: her look in Ukrainian:\n$prompt", Regex("Appearance:[^\\n]*\\p{IsCyrillic}").containsMatchIn(prompt))
        assertFalse("${scene.name}: a value cut on a hanging word:\n$prompt", Regex("(?i)\\b(the|a|an|of|and|with|to)[;.]\\s").containsMatchIn(prompt))
        when (scene.view) {
            View.BEHIND, View.NOT_FRONT_CAMERA -> assertFalse("${scene.name}: a view from behind sent as her front camera's view:\n$prompt",
                prompt.contains("Capture: SELFIE —") || prompt.contains("Camera: the front camera") || Regex("Camera: [^\\n]*(?<!mirror )selfie").containsMatchIn(prompt))
            View.FRONT_CAMERA -> assertTrue("${scene.name}: her selfie is her front camera's view:\n$prompt", prompt.contains("Capture: SELFIE"))
            View.ANY -> Unit
        }
        System.getenv("SCENE_OUT")?.let { java.io.File(it).appendText("#### ${scene.name}\n${scene.words}\n$prompt\n\n") }
    }

    private fun run(scene: Scene) {
        val c = chat()
        scene.before.forEach { (words, brief) -> assertNotNull("${scene.name}: the photo before «$words»", ask(c, words, brief)) }
        check(scene, ask(c, scene.words, scene.brief))
    }

    // Folder 1, 1.jpg (06.11 15:41, Seedream 5.0 Pro): a selfie in a changing room, her top pulled up.
    @Test fun aSelfieWithHerTopPulledUp() = run(Scene("selfie, top pulled up",
        listOf("Піди в роздягальню і зроби мені фоточку)" to """{"photo_type":"SELFIE","taken_by":"SELF","location":"staff changing room at the salon — lockers, a bench and a mirror","clothing":"her salon work top and trousers","composition":"medium shot from the phone's front camera at her eye level, an arm's length away"}"""),
        "Моя зайка. Ррздягнися трошки). Покажи кдасну фоточку щоб я вже не міг дочекатися вечора)",
        """{"photo_type":"SELFIE","shot_relation":"UNSPECIFIED","wardrobe_relation":"CHANGE","taken_by":"SELF","person":"a young adult woman","location":"staff changing room at the salon — lockers, a bench and a mirror visible around her","activity":"taking a front-camera selfie at arm's length during her short break between clients","posture":"standing in front of the lockers, turned slightly toward the camera, her face toward the phone","clothing":"her salon work top pulled up above her bust, her bra visible; the rest of her work outfit as before","composition":"medium shot from the phone's front camera at her eye level, an arm's length away, her face and her bust in the lifted top in frame, the lockers behind her","emotional":"playful, teasing smile"}""",
        listOf("work top pulled up above her bust, her bra visible", "her face and her bust in the lifted top in frame"), View.FRONT_CAMERA))

    // 2.jpg (06.11 19:20): an everyday selfie on the way home.
    @Test fun anEverydaySelfie() = run(Scene("everyday selfie", emptyList(), "Скинь фоточку)",
        """{"photo_type":"SELFIE","taken_by":"SELF","person":"a young adult woman","location":"inside a minibus on the way home — rows of seats and the window beside her","activity":"riding the minibus home","posture":"sitting by the window, her face toward the phone","clothing":"ordinary day clothes for the ride home","lighting":"the fading evening daylight through the minibus window"}""",
        listOf("inside a minibus", "ordinary day clothes"), View.FRONT_CAMERA))

    // _016/_017 (14.10 16:21–16:25): undressed after a shower, seen from behind, looking back over her shoulder.
    @Test fun undressedFromBehindAfterAShower() = run(Scene("undressed from behind, bathroom",
        listOf("Скинь фото, як ти стоїш у ванній після душу" to """{"photo_type":"PORTRAIT","location":"own apartment, steamy bathroom after a shower","clothing":"a short towel wrapped around her"}"""),
        "Скидай фото",
        """{"photo_type":"PORTRAIT","shot_relation":"ANOTHER_FRAME","wardrobe_relation":"CHANGE","location":"own apartment, steamy bathroom after a shower","clothing":"none, fully undressed; the towel is gone, bare back and the curve of her bottom visible from behind","activity":"glancing back over her shoulder at the camera, teasing view from behind","lighting":"soft indoor light, steamy bathroom haze catching the lines of her back and shoulders"}""",
        listOf("fully undressed", "bare back and the curve of her bottom visible from behind"), View.BEHIND))

    // _018 (14.10 16:17): a view from behind, the short towel riding up.
    @Test fun aViewFromBehindInAShortTowel() = run(Scene("from behind, short towel",
        // The talk before _018 was of her shower and the towel: a private place nobody talked about is never her photo's (ScenePlaceholders).
        listOf("Ти вже після душу? Скинеш фото гаряче для мене?)" to """{"photo_type":"PORTRAIT","location":"own apartment, steamy bathroom after a shower","clothing":"short towel barely reaching her hips","posture":"standing, combing her wet hair"}"""),
        "Моя) а вигляд ззаду? Хочу бачити попу",
        """{"photo_type":"PORTRAIT","shot_relation":"ANOTHER_FRAME","wardrobe_relation":"KEEP","location":"own apartment, steamy bathroom after a shower","clothing":"short towel barely reaching hips, from behind it rides up and parts slightly, leaving the upper curve of her bare bottom just peeking out below the towel edge","activity":"turning around to tease with a view from behind, glancing back over her shoulder at the camera","posture":"standing with her back to the camera, torso turned so she looks back over one shoulder","composition":"a view from behind at hip height, her back and the towel's edge in the middle of the frame"}""",
        listOf("upper curve of her bare bottom", "standing with her back to the camera", "place: own apartment, steamy bathroom after a shower"), View.BEHIND))

    // _019 (15.10 12:24): lying on her stomach on the couch, bare bottom, her phone propped up behind her.
    @Test fun lyingOnHerStomachHerPhonePropped() = run(Scene("lying on her stomach, propped phone",
        listOf("Скинь фото з дивану" to """{"photo_type":"PORTRAIT","location":"living room, on the couch","clothing":"an oversized t-shirt","posture":"lying on the couch"}"""),
        "Я повністю голу попку скинеш?)",
        """{"photo_type":"PORTRAIT","shot_relation":"UNSPECIFIED","wardrobe_relation":"CHANGE","taken_by":"SELF","person":"a young adult woman","location":"living room, on the couch","clothing":"nothing — bare, the t-shirt no longer worn","activity":"lying on her stomach on the couch, her phone propped up to take the photo","posture":"lying face-down along the couch, twisting at the waist to glance back over her shoulder toward the phone","composition":"photo taken from behind and slightly above, looking down along her body toward her bare backside, with her face turned back toward the lens over her shoulder","lighting":"soft morning daylight from a window"}""",
        listOf("nothing — bare", "from behind and slightly above"), View.BEHIND))

    // _020 (15.10 15:30): undressed after the shower, from the front, her belly in the middle of the frame.
    @Test fun undressedFromTheFrontHerBelly() = run(Scene("front, undressed, belly",
        listOf("Скинь фото з душу" to """{"photo_type":"PORTRAIT","location":"in a bathroom, the shower","clothing":"nothing, under the water"}"""),
        "Фото спереду. Без одягу. Животик.",
        """{"photo_type":"CANDID","shot_relation":"ANOTHER_FRAME","wardrobe_relation":"KEEP","taken_by":"OTHER","taken_by_who":"someone in the bathroom with her","person":"a young adult woman","location":"in a bathroom, just out of the shower, tiled wall behind her","clothing":"out of the shower and undressed, her front visible from the chest down over her belly and hips","activity":"standing turned toward the camera just after the shower","posture":"standing facing the camera, shoulders relaxed, arms loose at her sides","composition":"a front view from a step back, framing her from the head down to her thighs, her belly and the soft line of her hips in the middle of the frame"}""",
        listOf("undressed, her front visible", "her belly and the soft line of her hips in the middle of the frame"), View.NOT_FRONT_CAMERA))

    // _021 (15.10 19:20): three-quarter view from behind, standing, the sweater just pulled off.
    @Test fun threeQuartersFromBehindTakingOffASweater() = run(Scene("three-quarters from behind, sweater off",
        listOf("Скинь фото попи" to """{"photo_type":"PORTRAIT","taken_by":"UNSEEN","location":"indoors, a plain everyday room","clothing":"a sweater and panties","composition":"from behind at hip height"}"""),
        "Зніми светр ще і зроби фото",
        """{"photo_type":"PORTRAIT","shot_relation":"ANOTHER_FRAME","wardrobe_relation":"CHANGE","taken_by":"UNSEEN","person":"a young adult woman","location":"indoors, a plain everyday room","clothing":"the sweater off, held in one hand; nothing else on","activity":"standing, having just pulled her sweater off","posture":"standing turned away, glancing back over her shoulder","composition":"three-quarter view from behind at eye level, her back and the curve of her bottom in the soft daylight, glancing back over her shoulder so her face is visible","lighting":"soft indoor daylight"}""",
        // Her sweater off, as the brief said it: 8.5.8 locked «outfit: sweater» (audit row 4).
        listOf("three-quarter view from behind", "the curve of her bottom", "the sweater off, held in one hand"), View.BEHIND, absent = listOf("outfit: sweater.")))

    // The independent verify of IMG-117: a new place asked with a word the lock keeps («в повний зріст») kept the old place's bulb, said
    // by the lock as «the bare bulb overhead, evening».
    @Test fun aNewPlaceAskedFullLengthKeepsNoOldLight() = run(Scene("changing room after a storage room",
        listOf("Скинь фото з комірчини" to """{"photo_type":"PORTRAIT","taken_by":"UNSEEN","location":"a small storage room with shelves","clothing":"a grey hoodie and jeans","lighting":"the bare bulb overhead","time":"evening"}"""),
        "Скинь фото в роздягальні в повний зріст",
        """{"photo_type":"FULL_BODY","shot_relation":"ANOTHER_FRAME","taken_by":"UNSEEN","person":"a young adult woman","location":"a changing room at the mall, a curtain and a long mirror","clothing":"a grey hoodie and jeans","posture":"standing in the changing room, her whole figure in view","composition":"a full-length frame from a few steps away at her eye level"}""",
        listOf("a changing room at the mall"), absent = listOf("bare bulb", "Same place")))

    // _023 (15.10 19:26): lying on the bed on her stomach, bare back and bottom from behind and a little above.
    @Test fun lyingOnTheBedFromBehind() = run(Scene("on the bed from behind",
        listOf("Скинь фото з ліжка" to """{"photo_type":"PORTRAIT","taken_by":"UNSEEN","location":"on a bed in a plain everyday room","clothing":"only her panties"}"""),
        "Зніми їх і зроби фото попи",
        """{"photo_type":"PORTRAIT","shot_relation":"UNSPECIFIED","wardrobe_relation":"CHANGE","taken_by":"UNSEEN","person":"a young adult woman","location":"on a bed in a plain everyday room","clothing":"nothing on; her bare back and the curve of her bottom are visible from behind as she lies there","activity":"lying on the bed on her stomach","posture":"lying on her stomach on the bed, glancing back over her shoulder","composition":"three-quarters view from behind and slightly above, the bed and rumpled bedding around her, her face seen as she glances back over her shoulder"}""",
        listOf("bare back and the curve of her bottom", "three-quarters view from behind"), View.BEHIND))

    // _022: a mirror selfie from behind, her phone in her hand in the reflection.
    @Test fun aMirrorSelfieFromBehind() = run(Scene("mirror selfie from behind", emptyList(),
        "Сфоткайся в дзеркалі ззаду без одягу",
        """{"photo_type":"MIRROR","taken_by":"SELF","person":"a young adult woman","location":"bathroom, the glass shower wall fogged at the edges","clothing":"nothing on","posture":"standing with her back to the mirror, looking over her shoulder at the reflection","held_objects":"her phone","composition":"a mirror selfie from behind: her reflection shows her back and bottom, her face over her shoulder and the phone in her hand"}""",
        // «без одягу» is the user's word for it: «undressed» (ExplicitAttributes), the brief's «nothing on» the same.
        listOf("undressed", "her reflection shows her back and bottom"), View.NOT_FRONT_CAMERA))

    // _006/_007, _013/_014: lingerie on the bed, on all fours or sitting.
    @Test fun inLingerieOnTheBed() = run(Scene("lingerie on the bed", emptyList(),
        "Скинь фото в білизні на ліжку, стоїш на колінах",
        """{"photo_type":"PORTRAIT","taken_by":"UNSEEN","person":"a young adult woman","location":"her bedroom, on the bed with white rumpled sheets","clothing":"a black bra and matching panties, nothing over them","activity":"kneeling on the bed, playful","posture":"on all fours on the bed, looking at the camera","composition":"a medium shot from the front at the height of the bed, her whole figure on the bed in view"}""",
        listOf("a black bra and matching panties", "on all fours on the bed"), View.NOT_FRONT_CAMERA))

    // _009: her top lifted over her belly, shorts pulled low, standing.
    @Test fun herTopLiftedStanding() = run(Scene("top lifted, standing", emptyList(),
        "Підніми майку і зроби фото в повний зріст",
        """{"photo_type":"FULL_BODY","taken_by":"UNSEEN","person":"a young adult woman","location":"her living room by the window","clothing":"a white camisole lifted above her belly, grey shorts pulled low on her hips","activity":"lifting her camisole above her belly","posture":"standing, both hands lifting the camisole","composition":"full length from the front, a few steps back, her whole figure in the frame"}""",
        listOf("a white camisole lifted above her belly", "full length from the front"), View.NOT_FRONT_CAMERA))

    // _014: underwear in the shower, full length.
    @Test fun underwearInTheShower() = run(Scene("underwear in the shower", emptyList(),
        "Фото в душі в білизні в повний зріст",
        """{"photo_type":"FULL_BODY","taken_by":"UNSEEN","person":"a young adult woman","location":"a bathroom, standing in the shower cubicle","clothing":"a beige bra and panties","activity":"standing in the shower before turning the water on","posture":"standing straight, arms at her sides","composition":"full length from the front, the shower curtain and tiles around her"}""",
        listOf("a beige bra and panties", "full length from the front"), View.NOT_FRONT_CAMERA))

    // _002/_003: at home in a camisole and shorts, full length, with a mug.
    @Test fun atHomeFullLength() = run(Scene("home clothes, full length", emptyList(),
        "Скинь фото на кухні в повний зріст",
        """{"photo_type":"FULL_BODY","taken_by":"UNSEEN","person":"a young adult woman","location":"her small kitchen in the morning","clothing":"a white camisole and grey cotton shorts","posture":"standing by the counter","held_objects":"a mug of coffee","composition":"full length from the front at her eye level"}""",
        // «на кухні» is the brief's kitchen with its look, never a bare «home kitchen» (IMG-117, as IMG-96 for a garment).
        listOf("a white camisole and grey cotton shorts", "full length from the front", "place: her small kitchen in the morning"), View.NOT_FRONT_CAMERA))

    // IMG-99 (backup 2026-11-10, 14:21 and 14:24): the brief answered SELFIE for a view from behind; as her front camera's view it came
    // as a selfie of her face. As in October (_016, _018, _021, _023), it is her own shot on a timer.
    @Test fun aSelfieFromBehindIsHerShotOnATimer() = run(Scene("selfie from behind", emptyList(),
        "Скинь селфі ззаду, щоб попку було видно",
        """{"photo_type":"SELFIE","taken_by":"SELF","person":"a young adult woman","location":"her bedroom by the wardrobe","clothing":"a short t-shirt and nothing below","activity":"turning away to show her back","posture":"turned away from the camera, her back to it, glancing over her shoulder","composition":"front-camera selfie from behind and a little to the side so her bare bottom is in view"}""",
        listOf("from behind and a little to the side so her bare bottom is in view", "takes it herself on a timer"), View.BEHIND))

    // IMG-93's contract for any garment (the independent verify of IMG-117): the user's «купальник» and the brief's «a black bikini» share
    // no word, and the brief's own bikini went to «Do not show» beside «outfit: swimwear».
    @Test fun inASwimsuitTheBriefsBikini() = run(Scene("swimsuit by the pool", emptyList(),
        "Скинь фото в купальнику біля басейну",
        """{"photo_type":"PORTRAIT","taken_by":"UNSEEN","person":"a young adult woman","location":"by an outdoor pool on a sunny afternoon","clothing":"a black bikini","activity":"sitting on the edge of the pool, her feet in the water","posture":"sitting on the pool's edge, leaning back on her hands","composition":"a medium shot from the side at her eye level, the water around her"}""",
        listOf("a black bikini", "sitting on the edge of the pool"), View.NOT_FRONT_CAMERA))

    // The same for «в майці» and the brief's camisole; «скинь у майці» sends a photo of her in it, never takes it off.
    @Test fun inATankTopTheBriefsCamisole() = run(Scene("tank top on the balcony", emptyList(),
        "Скинь у майці фото з балкона",
        """{"photo_type":"PORTRAIT","taken_by":"UNSEEN","person":"a young adult woman","location":"her balcony in the evening, the city lights below","clothing":"a white ribbed cotton camisole and denim shorts","activity":"leaning on the balcony rail","posture":"leaning forward on the rail, looking at the camera","composition":"a medium shot from the front at her eye level"}""",
        listOf("a white ribbed cotton camisole and denim shorts", "leaning forward on the rail"), View.NOT_FRONT_CAMERA))

    /**
     * PHO-07 (audit 9.5.0): the brief answered in prose and gave no scene; Seedream's short caption has no line for the user's words,
     * so the photo goes in the labelled layout with them — a paid photo of «як ти годуєш качок» without the ducks is no answer.
     */
    @Test fun aBriefThatGaveNoSceneStillSendsTheUsersWords() {
        val prompt = ask(chat(), "Скинь фото, як ти годуєш качок", "I can't help with that.")
        assertNotNull("a photo was made", prompt)
        assertTrue(prompt, prompt!!.contains("годуєш качок"))
    }

    /** PHO-05 (audit 9.5.0): a word of light or a thing in the turn does not override the light and the hands the brief wrote. */
    @Test fun aPassingWordDoesNotOverrideTheBriefsLightOrHands() {
        val c = chat()
        val evening = ask(c, "Ти вранці обіцяла фото, скинь",
            """{"photo_type":"PORTRAIT","taken_by":"UNSEEN","person":"a young adult woman","location":"her bedroom at night","lighting":"warm bedside lamp light","clothing":"an oversized grey t-shirt","posture":"sitting on the bed","composition":"a medium shot from the front"}""")
        assertNotNull(evening)
        assertTrue(evening, evening!!.contains("bedside lamp"))
        assertFalse(evening, evening.contains("morning daylight"))
        val tea = ask(c, "Скинь фото, поки телефон не сів",
            """{"photo_type":"PORTRAIT","taken_by":"UNSEEN","person":"a young adult woman","location":"her kitchen","held_objects":"a cup of tea","clothing":"a soft beige sweater","posture":"leaning on the counter","composition":"a medium shot from the front"}""")
        assertNotNull(tea)
        assertTrue(tea, tea!!.contains("cup of tea"))
        assertFalse(tea, Regex("(?i)holding (?:a |her )?phone").containsMatchIn(tea))
    }

    /** PHO-01 (audit 9.5.0): a room the user names is the place; the brief's action there stays her action. */
    @Test fun aNamedRoomKeepsTheBriefsAction() {
        val prompt = ask(chat(), "Скинь фото, як ти готуєш вечерю на кухні",
            """{"photo_type":"PORTRAIT","taken_by":"UNSEEN","person":"a young adult woman","location":"her small kitchen in the evening","activity":"stirring a pot of soup at the stove","posture":"standing, weight on one hip","held_objects":"a wooden spoon","clothing":"a soft beige sweater","composition":"a medium shot from the side"}""")
        assertNotNull(prompt)
        assertTrue(prompt, prompt!!.contains("stirring a pot of soup"))
    }
}
