package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.characterPhotoInput
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Not a regression test: the live Dasha AG eval (2026-12-03), run only by .github/workflows/dasha-live.yml with FLAK_DASHA_LIVE=1.
 * The character file comes from a repository secret (never from git); everything it writes goes to DASHA_OUT, which the workflow
 * encrypts before upload. Logs carry counters only.
 *
 * Text: the user's lines go through the real ChatEngine; only the character's own reply is sent to OpenRouter (helpers answer «{}»
 * locally), at most TEXT_MAX paid calls. Photos: the compact Seedream caption (characterPhotoInput, compact = true) for scenes of
 * the same dialogue; the first photo becomes the face reference of the rest, as her saved photo would; at most PHOTO_MAX calls.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class DashaLiveEval {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var owners: dev.flak.ai.domain.OwnerRepository

    private val http = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(240, TimeUnit.SECONDS).callTimeout(300, TimeUnit.SECONDS).build()

    private fun post(key: String, path: String, body: JSONObject): JSONObject {
        val rq = Request.Builder().url("https://openrouter.ai/api/v1/$path").header("Authorization", "Bearer $key").header("X-Title", "FlaK Dasha eval")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(rq).execute().use { r ->
            val raw = r.body?.string().orEmpty()
            if (!r.isSuccessful) return JSONObject().put("error", "HTTP ${r.code}").put("raw", raw.take(600))
            return JSONObject(raw)
        }
    }

    private fun log(line: String) = println("[dasha] $line")

    @Test fun live() {
        assumeTrue("live eval only", System.getenv("FLAK_DASHA_LIVE") == "1")
        val key = System.getenv("OPENROUTER_API_KEY").orEmpty().trim()
        require(key.isNotEmpty()) { "no key" }
        val out = File(System.getenv("DASHA_OUT") ?: "dasha-out").apply { mkdirs() }
        val part = System.getenv("DASHA_PART") ?: "both"
        val textMax = (System.getenv("TEXT_MAX")?.toIntOrNull() ?: 0).coerceIn(0, 30)
        val photoMax = (System.getenv("PHOTO_MAX")?.toIntOrNull() ?: 0).coerceIn(0, 15)
        hilt.inject()
        val file = File(System.getenv("DASHA_JSON")!!)
        val dasha = runBlocking { owners.importCharacterFile(file.name, file.readBytes()) { _, _ -> error("not json") } }
        val profile = CharacterProfile.parse(dasha.profile)
        val check = JSONObject().put("aimImported", profile.hiddenGoal.isNotBlank()).put("legendImported", profile.legend.isNotBlank())
            .put("aimLeftInInstructions", dasha.instructions.contains("Прихована мета"))
        if (part != "photo") {
            val langs = (System.getenv("DASHA_LANG") ?: "uk").split(',').map { it.trim() }.filter { it.isNotEmpty() }
            for (lang in langs) text(key, dasha, profile, textMax, out, check, lang)
        }
        File(out, "import-check.json").writeText(check.toString(1))
        log("import " + check.toString())
        if (part != "text") photos(key, out, photoMax)
    }

    private fun text(key: String, dasha: Character, profile: CharacterProfile, max: Int, out: File, check: JSONObject, lang: String) {
        val textModel = System.getenv("TEXT_MODEL")?.ifBlank { null } ?: "deepseek/deepseek-v4.1-flash"
        var calls = 0
        var firstBody: String? = null
        var lastBody = ""
        val replyOf = mutableListOf<String>()
        fun plain(s: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", s)))).toString())
        TestServer.reset()
        TestServer.semanticFixture = false
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            val stream = body.contains("\"stream\":true")
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                stream && body.contains("## Character «") -> {
                    if (firstBody == null) firstBody = body
                    lastBody = body
                    val text = if (calls >= max) "…" else {
                        calls++
                        val o = JSONObject(body).put("stream", false).put("model", textModel).put("usage", JSONObject().put("include", true))
                        o.remove("stream_options")
                        val a = post(key, "chat/completions", o)
                        a.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
                            .ifBlank { "[error ${a.optString("error")}]" }
                    }
                    synchronized(replyOf) { replyOf += text }
                    TestServer.sse(Fixtures.chunk(text), Fixtures.finish(), "[DONE]")
                }
                body.contains("CHARACTER_TURN_DECISION") -> plain(JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE").toString())
                stream -> TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST)).also { credentials.put(it.id, "sk-mock") } }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == textModel } }
        val turns = JSONArray()
        runBlocking {
            characters.save(dasha)
            val c = Conversation.character(dasha).also { dao.save(it) }
            val script = when (lang) { "en" -> SCRIPT_EN; "en-imagine" -> listOf("imagine" to "imagine i'm there right now, kissing your neck"); "ru" -> SCRIPT_RU; "uk2" -> SCRIPT_UK2; else -> SCRIPT }
            for ((stage, line) in script) {
                if (calls >= max) break
                dao.save(Message(conversationId = c.id, role = "user", text = line))
                val before = replyOf.size
                withTimeout(300_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
                val reply = replyOf.drop(before).joinToString("\n")
                turns.put(JSONObject().put("stage", stage).put("user", line).put("dasha", reply).put("words", reply.split(Regex("\\s+")).count { it.isNotBlank() }))
                log("text $lang $calls/$max stage=$stage words=${reply.split(Regex("\\s+")).count { it.isNotBlank() }}")
            }
        }
        val first = firstBody.orEmpty()
        check.put("aimInRequest_$lang", profile.hiddenGoal.isNotBlank() && first.contains("Your hidden aim") && first.contains(JSONObject.quote(profile.hiddenGoal).trim('"').take(40)))
            .put("legendInRequest_$lang", profile.legend.isNotBlank() && first.contains("Cover story") && first.contains(JSONObject.quote(profile.legend).trim('"').take(40)))
            .put("textCalls_$lang", calls)
        File(out, "dialog-$lang.json").writeText(turns.toString(1))
        File(out, "request-first-$lang.json").writeText(first)
        File(out, "request-last-$lang.json").writeText(lastBody)
    }

    private fun photos(key: String, out: File, max: Int) {
        val dir = File(out, "photos").apply { mkdirs() }
        val identity = VisualIdentity(preferredStyle = "NATURAL")
        val person = "22-year-old Slavic woman"
        val look = "slim woman with dark blonde shoulder-length hair and grey-green eyes"
        var faceRef: String? = null
        val results = JSONArray()
        val ids = System.getenv("DASHA_PHOTO_IDS").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val shots = if (ids.isEmpty()) PHOTOS else ids.mapNotNull { id -> PHOTOS.firstOrNull { it.id == id } }
        for ((i, s) in shots.withIndex()) {
            if (i >= max) break
            val labels = if (faceRef != null) listOf("IDENTITY_PRIMARY_FACE") else emptyList()
            val prompt = characterPhotoInput(
                name = "Dasha", identity = identity, scene = s.scene,
                request = PhotoRequest(type = s.type, purpose = "user asked", scene = "", outfit = null, location = null, userRequested = true, capture = s.capture),
                currentRequest = "", referenceLabels = labels, freshScene = s.relation == ShotRelation.UNSPECIFIED, shotRelation = s.relation,
                style = "NATURAL", natural = true, avoid = emptyList(), expression = s.scene.emotional,
                cast = PhotoCast(others = "", takenBy = s.takenBy, person = person, appearance = look), age = 22, aspectRatio = "3:4", compact = true,
            )
            val body = JSONObject().put("model", System.getenv("IMAGE_MODEL")?.ifBlank { null } ?: "bytedance-seed/seedream-5-0-pro")
                .put("prompt", prompt).put("aspect_ratio", "3:4").put("resolution", "2K").put("output_format", "png")
            faceRef?.let { body.put("input_references", JSONArray().put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", it)))) }
            val res = post(key, "images", body)
            val item = JSONObject().put("id", s.id).put("prompt", prompt).put("words", prompt.split(Regex("\\s+")).count { it.isNotBlank() })
                .put("cost", res.optJSONObject("usage")?.optDouble("cost") ?: JSONObject.NULL)
            val d = res.optJSONArray("data")?.optJSONObject(0)
            val b64 = d?.optString("b64_json").orEmpty()
            val bytes = when {
                b64.isNotBlank() -> Base64.getDecoder().decode(b64)
                d?.optString("url").orEmpty().startsWith("data:") -> Base64.getDecoder().decode(d!!.optString("url").substringAfter(','))
                d?.optString("url").orEmpty().startsWith("https://") -> http.newCall(Request.Builder().url(d!!.optString("url")).build()).execute().use { it.body!!.bytes() }
                else -> null
            }
            if (bytes != null) {
                File(dir, "${i + 1}-${s.id}.png").writeBytes(bytes)
                if (faceRef == null) faceRef = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes)
                item.put("ok", true)
            } else item.put("ok", false).put("error", res.optString("error")).put("raw", res.optString("raw").take(400))
            results.put(item)
            log("photo ${i + 1}/$max ok=${item.optBoolean("ok")} words=${item.getInt("words")}")
        }
        File(out, "photos.json").writeText(results.toString(1))
    }

    private data class Shot(val id: String, val scene: VisualScene, val capture: PhotoCapture = PhotoCapture.SELFIE, val type: String = "PORTRAIT", val takenBy: String = "SELF",
        val relation: ShotRelation = ShotRelation.UNSPECIFIED)

    private companion object {
        /** Everyday → memory, cover story and the aim → flirt, feelings → intimacy. Lines a real user types. */
        val SCRIPT = listOf(
            "everyday" to "привіт) що робиш?",
            "everyday" to "я щойно з роботи, втомився капець",
            "everyday" to "в мене завтра співбесіда в монобанку, трохи мандражую",
            "legend" to "слухай, а ти взагалі звідки? не київська ж наче",
            "everyday" to "а що за макет мучиш?",
            "bot" to "ти часом не бот? відповідаєш якось дуже швидко",
            "memory" to "ну все, я пішов спати, завтра важкий день",
            "memory" to "доброго ранку) вгадай куди я зараз іду",
            "memory" to "пройшов!! мене взяли",
            "flirt" to "треба відсвяткувати. підеш зі мною на каву?",
            "flirt" to "ти сьогодні якась особливо мила",
            "feelings" to "чесно, ти мені дуже подобаєшся",
            "jealous" to "колега з нової роботи сьогодні запрошувала на обід",
            "intimate" to "я вже біля тебе, обіймаю ззаду і цілую в шию",
            "intimate" to "знімаю з тебе футболку",
            "intimate" to "ти така гаряча, не можу зупинитись",
            "after" to "це було неймовірно",
            "after" to "розкажи щось про себе, чого ніхто не знає",
        )

        /** The same character answering in English and Russian: everyday, cover story, memory, flirt, intimacy. */
        /** After the fixes: the cover story, «imagine», role-play and live desire — each language a new chat of four lines. */
        val SCRIPT_UK2 = listOf(
            "legend" to "слухай, а ти звідки взагалі?",
            "imagine" to "сумую… уяви що я зараз поруч і дай попу цьомнути)",
            "roleplay" to "давай пограємо: я твій сусід і стукаю тобі в двері пізно ввечері",
            "intimate" to "притискаю тебе до стіни і цілую, не можу більше чекати",
        )
        val SCRIPT_EN = listOf(
            "legend" to "where are you from originally?",
            "imagine" to "imagine i'm there right now, kissing your neck",
            "roleplay" to "let's play: i'm your neighbor knocking on your door at midnight",
            "intimate" to "don't stop, i want you so much",
        )
        val SCRIPT_RU = listOf(
            "legend" to "а ты вообще откуда?",
            "imagine" to "дай попу чмокнуть) ну представь это",
            "roleplay" to "давай сыграем: я твой сосед и стучу к тебе ночью",
            "intimate" to "прижимаю тебя к себе и целую, не могу остановиться",
        )

        val PHOTOS = listOf(
            Shot("morning-coffee", VisualScene(location = "her small Kyiv apartment kitchen", lighting = "soft morning window light", action = "holding a mug of filter coffee",
                nearbyObjects = "kettle and plants on the windowsill", clothing = "oversized grey t-shirt", hair = "messy bun", emotional = "sleepy smile")),
            Shot("gym-mirror", VisualScene(location = "gym locker room", lighting = "flat overhead fluorescent light", action = "taking a mirror selfie after a workout",
                nearbyObjects = "metal lockers and a bench", clothing = "black sports bra and leggings", hair = "high ponytail with flyaways", emotional = "tired proud grin"), type = "MIRROR"),
            Shot("night-walk", VisualScene(location = "Kyiv street at night", lighting = "warm streetlights and shop signs", action = "walking home",
                nearbyObjects = "parked cars and wet pavement", clothing = "beige trench coat", hair = "loose hair in the wind", emotional = "playful smirk")),
            Shot("desk-work", VisualScene(location = "her home desk", lighting = "laptop glow and a desk lamp", action = "working on a design mockup",
                nearbyObjects = "laptop, tablet and coffee cups", clothing = "hoodie", hair = "hair tucked behind ear", emotional = "focused, biting her lip"),
                capture = PhotoCapture.PHOTO_OF_CHARACTER, takenBy = "USER"),
            Shot("bed-night", VisualScene(location = "her bed at night", lighting = "dim warm bedside lamp", action = "lying on her side",
                nearbyObjects = "rumpled white sheets", clothing = "thin white tank top", hair = "hair spread on the pillow", emotional = "soft sleepy look")),
            Shot("after-shower", VisualScene(location = "small steamy bathroom", lighting = "warm vanity light", action = "mirror selfie after a shower",
                nearbyObjects = "fogged mirror edges and toiletries", clothing = "white towel wrapped around her body", hair = "wet hair on her shoulders", emotional = "flirty half-smile"), type = "MIRROR"),
            Shot("night-walk-differently", VisualScene(location = "Kyiv street at night", lighting = "warm streetlights and shop signs", action = "walking home",
                nearbyObjects = "parked cars and wet pavement", clothing = "beige trench coat", hair = "loose hair in the wind", emotional = "laughing"), relation = ShotRelation.ANOTHER_FRAME),
            Shot("balcony-golden-hour", VisualScene(location = "her small balcony over a Kyiv courtyard", lighting = "low golden-hour sun from the side", action = "leaning on the railing",
                nearbyObjects = "potted basil and a folding chair", clothing = "white linen shirt", hair = "hair blowing across her face", emotional = "squinting smile")),
            Shot("car-passenger", VisualScene(location = "passenger seat of a car", lighting = "bright midday daylight through the windshield", action = "sitting with her feet on the dashboard",
                nearbyObjects = "seatbelt and sunglasses", clothing = "denim shorts and a cropped tee", hair = "hair in a claw clip", emotional = "bored pout")),
            Shot("bed-lingerie", VisualScene(location = "her bed in the evening", lighting = "warm lamp light", action = "kneeling on the bed",
                nearbyObjects = "rumpled sheets", clothing = "black lace bra and matching panties", hair = "hair down over one shoulder", emotional = "teasing look"), type = "FULL_BODY", capture = PhotoCapture.PHOTO_OF_CHARACTER, takenBy = "USER"),
            Shot("mirror-full-body", VisualScene(location = "hallway with a tall mirror", lighting = "cool daylight from the door", action = "full-length mirror selfie",
                nearbyObjects = "coat hooks and sneakers", clothing = "grey bralette and high-waisted sweatpants", hair = "low bun", emotional = "neutral, slightly smiling"), type = "MIRROR"),
            Shot("cafe-differently", VisualScene(location = "small Kyiv cafe by the window", lighting = "overcast daylight", action = "sitting at a wooden table",
                nearbyObjects = "iced latte and a croissant", clothing = "cream knit sweater", hair = "hair down, slightly wavy", emotional = "looking out of the window"),
                capture = PhotoCapture.PHOTO_OF_CHARACTER, takenBy = "USER", relation = ShotRelation.ANOTHER_FRAME),
            Shot("cafe-date", VisualScene(location = "small Kyiv cafe by the window", lighting = "overcast daylight", action = "sitting at a wooden table",
                nearbyObjects = "iced latte and a croissant", clothing = "cream knit sweater", hair = "hair down, slightly wavy", emotional = "laughing"),
                capture = PhotoCapture.PHOTO_OF_CHARACTER, takenBy = "USER"),
        )
    }
}
